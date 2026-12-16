package recovery;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;

import static recovery.Snapshot.*;

/** A logical CSV record from one verified, immutable import. */
record PaymentSource(String snapshot, int row, String invoice, BigDecimal amount, LocalDate paidAt) {
    private record Record(int number, List<String> fields) {}

    private static Record lookup(ResultSet rows, String column, String file, String id) throws SQLException {
        byte[] content = rows.getBytes(column);
        require(sha(content).equals(rows.getString(column + "_hash")), "SOURCE_HASH");
        Record[] match = new Record[1];
        Csv.read(decode(content), HEADERS.get(file).split(",").length, (number, fields) -> {
            if (number > 1 && fields.getFirst().equals(id) && match[0] == null)
                match[0] = new Record(number, fields);
        });
        return match[0];
    }

    static PaymentSource find(RecoveryService store, Connection c, FindingReader.Finding finding,
                              String paymentId) throws SQLException, IOException {
        // The API has no snapshot selector. Fail closed if copies disagree or the payment
        // was already known when the finding's input snapshot was imported.
        try (var s = store.prepare(c, """
                select f.id, j.created_at > base.created_at as newer,
                       p.content as payment, p.digest as payment_hash,
                       i.content as invoice, i.digest as invoice_hash, m.content as manifest, f.digest
                from snapshot f join import_job j on j.tenant=f.tenant and j.id=f.job
                join source_file p on p.tenant=f.tenant and p.snapshot_id=f.id and p.name='payments.csv'
                join source_file i on i.tenant=f.tenant and i.snapshot_id=f.id and i.name='invoices.csv'
                join source_file m on m.tenant=f.tenant and m.snapshot_id=f.id and m.name='manifest.json'
                join calculation calc on calc.tenant=f.tenant
                join snapshot original on original.tenant=calc.tenant and original.id=calc.snapshot_id
                join import_job base on base.tenant=original.tenant and base.id=original.job
                where f.tenant=? and calc.id=? and j.status='SUCCEEDED'
                order by j.created_at, f.id
                """, finding.revisionId())) {
            s.setFetchSize(1);
            PaymentSource source = null;
            try (var rows = s.executeQuery()) {
                while (rows.next()) {
                    var payment = lookup(rows, "payment", "payments.csv", paymentId);
                    if (payment == null) continue;
                    require(rows.getBoolean("newer"), "PAYMENT_NOT_NEW");
                    var fields = payment.fields();
                    String invoiceId = fields.get(1);
                    var invoice = lookup(rows, "invoice", "invoices.csv", invoiceId);
                    require(invoice != null && finding.contractId().equals(invoice.fields().get(1))
                            && finding.period().equals(invoice.fields().get(2))
                            && "ACTIVE".equals(invoice.fields().get(4)), "PAYMENT_SCOPE");
                    byte[] manifest = rows.getBytes("manifest");
                    require(sha(manifest).equals(rows.getString("digest")), "SNAPSHOT_HASH");
                    var metadata = JSON.readTree(decode(manifest));
                    var hashes = metadata.path("files");
                    require(rows.getString("payment_hash").equals(hashes.path("payments.csv").textValue())
                            && rows.getString("invoice_hash").equals(hashes.path("invoices.csv").textValue()), "SOURCE_HASH");
                    LocalDate paid = LocalDate.parse(fields.get(3));
                    require(!paid.isAfter(LocalDate.parse(metadata.get("as_of").textValue())), "PAYMENT_DATE");
                    BigDecimal amount = new BigDecimal(fields.get(2)).setScale(2);
                    if (source == null) {
                        source = new PaymentSource(rows.getString("id"), payment.number(), invoiceId, amount, paid);
                    } else {
                        require(source.invoice.equals(invoiceId) && source.amount.equals(amount)
                                && source.paidAt.equals(paid), "RECONCILIATION_REQUIRED");
                    }
                }
            }
            require(source != null, "NOT_FOUND");
            return source;
        }
    }
}
