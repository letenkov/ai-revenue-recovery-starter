package recovery;

import javax.sql.DataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.UUID;

import static recovery.Snapshot.*;

record FindingReview(Decision decision, long expectedVersion, BigDecimal confirmedAmount, String reason) {
    enum Decision { CONFIRM, REJECT }

    FindingReview {
        require(decision != null && expectedVersion >= 0, "REVIEW_REQUEST");
        require(reason != null && !reason.isBlank() && !reason.contains("\0"), "REVIEW_REASON");
        require(confirmedAmount != null && confirmedAmount.scale() == 2 && confirmedAmount.signum() >= 0
                && confirmedAmount.precision() <= 19, "REVIEW_AMOUNT");
        // D10: never infer a missing amount or accept an ambiguous decision.
        require(decision == Decision.CONFIRM ? confirmedAmount.signum() > 0 : confirmedAmount.signum() == 0,
                "REVIEW_AMOUNT");
    }

    static FindingReview parse(byte[] bytes) {
        require(bytes.length <= 16_384, "REVIEW_SIZE");
        try {
            var body = JSON.readTree(decode(bytes));
            require(body != null && body.isObject() && body.size() == 4 && body.path("reason").isTextual()
                    && body.path("decision").isTextual(), "REVIEW_REQUEST");
            var version = body.path("expectedVersion");
            require(version.isIntegralNumber() && version.canConvertToLong(), "REVIEW_VERSION");
            String amount = body.path("confirmedAmount").textValue();
            require(amount != null && amount.matches("[0-9]+[.][0-9]{2}"), "REVIEW_AMOUNT");
            Decision decision = switch (body.get("decision").textValue()) {
                case "CONFIRM" -> Decision.CONFIRM;
                case "REJECT" -> Decision.REJECT;
                default -> throw new Csv.Invalid("REVIEW_DECISION", 0);
            };
            return new FindingReview(decision, version.longValue(), new BigDecimal(amount), body.get("reason").textValue());
        } catch (IOException e) {
            throw new Csv.Invalid("REVIEW_REQUEST", 0);
        }
    }

    FindingReader.Finding apply(DataSource db, Identity user, String findingId) throws Exception {
        user.require(Identity.Role.CONTROLLER);
        UUID id = FindingReader.uuid(findingId);
        var store = new RecoveryService(db, user);
        var reader = new FindingReader(db, user);
        return store.transaction(c -> {
            // Serialize against both another review and publication of a new calculation.
            try (var s = store.prepare(c, "select row_version from finding where tenant=? and id=? for update", id);
                 var rows = s.executeQuery()) {
                require(rows.next(), "NOT_FOUND");
                require(rows.getLong(1) == expectedVersion, "STALE_VERSION");
            }
            var current = reader.current(c, id);
            require(current.status().equals("CANDIDATE"), "ALREADY_REVIEWED");
            require(!current.evidenceIds().isEmpty(), "REVIEW_EVIDENCE");
            require(confirmedAmount.compareTo(new BigDecimal(current.potential())) <= 0, "REVIEW_AMOUNT");
            // Existing receipts belong to the case, even if the current calculation changed.
            require(confirmedAmount.compareTo(PaymentRecovery.total(store, c, id)) >= 0, "RECONCILIATION_REQUIRED");
            UUID correlation = UUID.randomUUID();
            store.execute(c, """
                    insert into finding_review(tenant,finding_id,revision_id,expected_version,decision,
                                               confirmed_amount,reason,actor,correlation_id)
                    values (?,?,?,?,?,?,?,?,?)
                    """, id, current.revisionId(), expectedVersion, decision.name(), confirmedAmount,
                    reason, user.actor(), correlation);
            int changed = store.execute(c, """
                    update finding set row_version=row_version+1
                    where tenant=? and id=? and current_revision=? and row_version=?
                    """, id, current.revisionId(), expectedVersion);
            require(changed == 1, "STALE_VERSION");
            var result = reader.current(c, id);
            store.audit(c, decision == Decision.CONFIRM ? "FINDING_CONFIRMED" : "FINDING_REJECTED", current.revisionId().toString(), correlation);
            return result;
        });
    }
}
