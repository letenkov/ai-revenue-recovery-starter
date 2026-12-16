package recovery;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static recovery.Snapshot.*;

/** Trusted loader. No connection or service crosses the boundary into tool dispatch. */
final class InvestigationData {
    final Reports.Card card;
    final Map<String,FindingReader.Fragment> evidence = new HashMap<>();
    final List<Map<String,String>> events = new ArrayList<>();
    final List<Map<String,String>> invoices = new ArrayList<>();
    final List<Map<String,String>> payments = new ArrayList<>();
    final Map<String,String> coverage = new LinkedHashMap<>();
    final Map<String,String> tariff = new LinkedHashMap<>();
    final boolean paymentsProvided;
    final String termEvidence;

    static InvestigationData open(DataSource db, Identity user, UUID finding, UUID revision) throws Exception {
        user.require(Identity.Role.ANALYST);
        try (var c = db.getConnection()) {
            c.setReadOnly(true);
            c.setAutoCommit(false);
            try (var statement = c.createStatement()) {
                statement.execute("set local statement_timeout = '5s'");
            }
            var current = new FindingReader(db, user).current(c, finding);
            require(current.revisionId().equals(revision), "NOT_FOUND");
            require(current.status().equals("CANDIDATE"), "NOT_CANDIDATE");
            var pinned = new Reports(db, user).load(c, finding, revision);
            c.commit();
            return new InvestigationData(pinned);
        }
    }

    private InvestigationData(Reports.Pinned pinned) throws Exception {
        card = pinned.card();
        var refs = pinned.evidence();
        var terms = new TreeMap<>(refs.terms());
        // JSONB key order can differ from the sorted order used to compute the input hash.
        var canonical = new Evidence(refs.snapshot(), refs.manifestHash(), refs.rows(), terms, refs.hashes());
        require(canonical.inputHash(card.contractId()).equals(card.inputHash()), "INPUT_HASH");
        paymentsProvided = refs.hashes().containsKey("payments.csv");
        var invoiceIds = new HashSet<String>();
        var month = YearMonth.parse(card.period());
        for (var fragment : card.evidence()) {
            evidence.put(fragment.id(), fragment);
            String file = fragment.sourceId();
            if (!HEADERS.containsKey(file)) continue;
            var fields = parse(fragment);
            switch (file) {
                case "contracts.csv" -> {
                    require(card.contractId().equals(fields.get("contract_id")), "SOURCE_SCOPE");
                    if (LocalDate.parse(fields.get("effective_from")).isAfter(month.atDay(1))
                            || LocalDate.parse(fields.get("effective_to_exclusive")).isBefore(month.plusMonths(1).atDay(1)))
                        continue;
                    require(tariff.isEmpty(), "TERM_SCOPE");
                    // The CSV approval flag is not an approval. Only pinned verified spans count.
                    fields.remove("approval_status");
                    tariff.putAll(fields);
                }
                case "payments.csv" -> payments.add(fields);
                default -> {
                    require(card.contractId().equals(fields.get("contract_id"))
                            && card.period().equals(fields.get("period")), "SOURCE_SCOPE");
                    switch (file) {
                        case "coverage.csv" -> coverage.putAll(fields);
                        case "service_events.csv" -> events.add(fields);
                        case "invoices.csv" -> {
                            invoiceIds.add(fields.get("invoice_id"));
                            invoices.add(fields);
                        }
                        default -> throw new Csv.Invalid("SOURCE_SCOPE", 0);
                    }
                }
            }
        }
        for (var payment : payments) require(invoiceIds.contains(payment.get("invoice_id")), "SOURCE_SCOPE");
        require(!coverage.isEmpty() && !tariff.isEmpty(), "MISSING_SOURCE");
        String version = tariff.get("version_id");
        var span = terms.get(version);
        require(span != null && span.file().equals(tariff.get("document_ref")), "TERM_SCOPE");
        termEvidence = card.revisionId() + "." + (refs.rows().size() + terms.headMap(version).size());
        require(evidence.containsKey(termEvidence) && evidence.get(termEvidence).excerpt().equals(span.quote()), "TERM_SCOPE");
    }

    private static Map<String,String> parse(FindingReader.Fragment fragment) {
        String[] keys = HEADERS.get(fragment.sourceId()).split(",");
        var result = new LinkedHashMap<String,String>();
        Csv.read(fragment.excerpt(), keys.length, (row, fields) -> {
            require(row == 1, "SOURCE_SCOPE");
            for (int i = 0; i < keys.length; i++) {
                String value = fields.get(i);
                if (Set.of("amount", "base_fee", "overage_price").contains(keys[i]))
                    value = new BigDecimal(value).setScale(2).toPlainString();
                require(value.length() <= 512, "FIELD_LIMIT");
                result.put(keys[i], value);
            }
        });
        result.put("evidenceId", fragment.id());
        return result;
    }
}
