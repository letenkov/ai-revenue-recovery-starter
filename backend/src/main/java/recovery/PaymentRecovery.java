package recovery;

import javax.sql.DataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;

import static recovery.Snapshot.*;

record PaymentRecovery(String paymentId, String allocationId, BigDecimal amount, long expectedVersion, String reason) {
    PaymentRecovery {
        require(valid(paymentId) && valid(allocationId) && valid(reason) && expectedVersion >= 0, "RECOVERY_REQUEST");
        require(amount != null && amount.scale() == 2 && amount.signum() > 0 && amount.precision() <= 19,
                "RECOVERY_AMOUNT");
    }

    private static boolean valid(String value) {
        return value != null && !value.isBlank() && !value.contains("\0");
    }

    static PaymentRecovery parse(byte[] bytes) {
        require(bytes.length <= 16_384, "RECOVERY_SIZE");
        try {
            var body = JSON.readTree(decode(bytes));
            require(body != null && body.isObject() && body.size() == 5, "RECOVERY_REQUEST");
            var version = body.path("expectedVersion");
            require(version.isIntegralNumber() && version.canConvertToLong(), "RECOVERY_VERSION");
            String amount = body.path("amount").textValue();
            require(amount != null && amount.matches("[0-9]+[.][0-9]{2}"), "RECOVERY_AMOUNT");
            return new PaymentRecovery(body.path("paymentId").textValue(), body.path("allocationId").textValue(),
                    new BigDecimal(amount), version.longValue(), body.path("reason").textValue());
        } catch (IOException e) {
            throw new Csv.Invalid("RECOVERY_REQUEST", 0);
        }
    }

    static BigDecimal total(RecoveryService store, Connection c, UUID findingId) throws SQLException {
        try (var s = store.prepare(c, """
                select coalesce(sum(amount),0) from recovery_allocation where tenant=? and finding_id=?
                """, findingId); var rows = s.executeQuery()) {
            rows.next();
            return rows.getBigDecimal(1);
        }
    }

    FindingReader.Finding apply(DataSource db, Identity user, String findingId, String key) throws Exception {
        user.require(Identity.Role.CONTROLLER);
        require(valid(key) && key.length() <= 256, "IDEMPOTENCY_KEY");
        UUID id = FindingReader.uuid(findingId);
        String keyHash = sha(key.getBytes(StandardCharsets.UTF_8));
        String digest = sha(JSON.writeValueAsBytes(List.of(id, this)));
        var store = new RecoveryService(db, user);
        var reader = new FindingReader(db, user);
        return store.transaction(c -> {
            try (var s = store.prepare(c, "select row_version from finding where tenant=? and id=? for update", id);
                 var rows = s.executeQuery()) {
                require(rows.next(), "NOT_FOUND");
                var replay = reader.replay(c, keyHash, digest);
                if (replay.isPresent()) return replay.get();
                require(rows.getLong(1) == expectedVersion, "STALE_VERSION");
            }

            var finding = reader.current(c, id);
            BigDecimal confirmed;
            try (var s = store.prepare(c, """
                    select confirmed_amount from finding_review
                    where tenant=? and finding_id=? and revision_id=? and decision='CONFIRM'
                    """, id, finding.revisionId()); var rows = s.executeQuery()) {
                require(rows.next(), "NOT_CONFIRMED");
                confirmed = rows.getBigDecimal(1);
            }
            try (var s = store.prepare(c, "select 1 from recovery_allocation where tenant=? and allocation_id=?",
                    allocationId); var rows = s.executeQuery()) {
                require(!rows.next(), "RECOVERY_CONFLICT");
            }
            BigDecimal next = total(store, c, id).add(amount);
            require(next.compareTo(confirmed) <= 0, "CONFIRMED_LIMIT");

            // A payment may be split. Serialize its balance across cases and snapshots.
            try (var s = store.prepare(c, "select pg_advisory_xact_lock(hashtext(?),hashtext(?))",
                    "payment:" + paymentId)) {
                s.execute();
            }
            var source = PaymentSource.find(store, c, finding, paymentId);
            try (var s = store.prepare(c, """
                    select coalesce(sum(amount),0) from recovery_allocation where tenant=? and payment_id=?
                    """, paymentId); var rows = s.executeQuery()) {
                rows.next();
                require(rows.getBigDecimal(1).add(amount).compareTo(source.amount()) <= 0, "PAYMENT_LIMIT");
            }

            UUID correlation = UUID.randomUUID();
            String status = next.compareTo(confirmed) == 0 ? "RECOVERED" : "PARTIALLY_RECOVERED";
            int inserted = store.execute(c, """
                    insert into recovery_allocation(tenant,allocation_id,finding_id,revision_id,payment_id,
                        snapshot_id,payment_row,invoice_id,amount,reason,actor,correlation_id,key_hash,request_hash,
                        result_version,result_status)
                    values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) on conflict do nothing
                    """, allocationId, id, finding.revisionId(), paymentId, source.snapshot(), source.row(),
                    source.invoice(), amount, reason, user.actor(), correlation, keyHash, digest, expectedVersion + 1, status);
            require(inserted == 1, "RECOVERY_CONFLICT");
            int changed = store.execute(c, """
                    update finding set row_version=row_version+1
                    where tenant=? and id=? and current_revision=? and row_version=?
                    """, id, finding.revisionId(), expectedVersion);
            require(changed == 1, "STALE_VERSION");
            store.audit(c, "RECOVERY_RECORDED", allocationId, correlation);
            return reader.current(c, id);
        });
    }
}
