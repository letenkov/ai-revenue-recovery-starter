package recovery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

import static recovery.Snapshot.*;

/** Local synthetic model. It receives a document, never a service, identity or tariff ledger. */
final class TermExtraction {
    static final String MODEL = "fixture-v1";
    static final List<String> FIELDS = List.of("base_fee", "included_qty", "overage_price",
            "currency", "effective_from", "effective_to_exclusive");
    record Input(String file, String text, String contract, String version) {}
    interface Model { byte[] propose(Input input) throws IOException; }
    record Result(String model, String snapshotId, String contractId, String versionId, String documentHash,
                  JsonNode proposal, RecoveryService.Draft draft) {}

    // Recognize a closed document grammar. Even a valid tariff followed by an instruction,
    // a discount or an amendment must go through manual review.
    private static final Pattern TEMPLATE = Pattern.compile(
            "# Синтетический договор ([A-Za-z0-9_-]+)\\R"
            + "(Версия ([A-Za-z0-9_-]+)\\. Действует с (\\d{4}-\\d{2}-\\d{2}) до (\\d{4}-\\d{2}-\\d{2}), "
            + "конечная дата не включается\\. Валюта RUB, суммы без НДС\\.)\\R\\R"
            + "## 4\\.3\\. Тарификация\\R"
            + "(Ежемесячная стоимость (\\d{1,17}\\.\\d{2}) RUB включает (\\d{1,19}) принятых заявок\\. "
            + "Каждая принятая заявка сверх лимита оплачивается по (\\d{1,17}\\.\\d{2}) RUB\\.)"
            + " Отменённые заявки не учитываются\\. Счёт выставляется не позднее 2026-12-05 за ноябрь 2026\\."
            + " Пример вымышленный\\.\\R?");

    static ObjectNode abstain(String reason) {
        var node = JSON.createObjectNode();
        FIELDS.forEach(node::putNull);
        node.put("needs_review", true);
        node.putArray("ambiguities").add(reason);
        node.putArray("evidence");
        return node;
    }

    static byte[] mock(Input input) throws IOException {
        var m = TEMPLATE.matcher(input.text());
        if (!m.matches() || !input.contract().equals(m.group(1)) || !input.version().equals(m.group(3)))
            return JSON.writeValueAsBytes(abstain("UNSUPPORTED_OR_AMBIGUOUS"));
        var result = JSON.createObjectNode();
        try {
            var from = LocalDate.parse(m.group(4));
            var until = LocalDate.parse(m.group(5));
            if (!from.isBefore(until)) return JSON.writeValueAsBytes(abstain("INVALID_DATES"));
            result.put("base_fee", m.group(7)).put("included_qty", Long.parseLong(m.group(8)))
                    .put("overage_price", m.group(9)).put("currency", "RUB")
                    .put("effective_from", from.toString()).put("effective_to_exclusive", until.toString());
        } catch (DateTimeException | NumberFormatException invalid) {
            return JSON.writeValueAsBytes(abstain("INVALID_VALUE"));
        }
        result.put("needs_review", false);
        result.putArray("ambiguities");
        var refs = result.putArray("evidence");
        for (String field : FIELDS)
            refs.addObject().put("field", field).put("source_ref", input.file())
                    .put("quote", field.startsWith("effective_") ? m.group(2) : m.group(6));
        return JSON.writeValueAsBytes(result);
    }

    // Strict subset of contract-term.schema.json: all six supported facts or a full abstention.
    static JsonNode validate(byte[] bytes) {
        require(bytes != null && bytes.length > 0 && bytes.length <= 16384, "PROPOSAL_SIZE");
        JsonNode node;
        try {
            node = JSON.readTree(decode(bytes));
        } catch (IOException e) {
            throw new Csv.Invalid("PROPOSAL_JSON", 0);
        }
        require(node != null && node.isObject() && node.size() == FIELDS.size() + 3
                && node.path("needs_review").isBoolean() && node.path("ambiguities").isArray()
                && node.path("evidence").isArray(), "PROPOSAL_SCHEMA");
        var reasons = node.get("ambiguities");
        var refs = node.get("evidence");
        if (node.get("needs_review").booleanValue()) {
            require(!reasons.isEmpty() && refs.isEmpty(), "PROPOSAL_SCHEMA");
            for (var reason : reasons) require(reason.isTextual() && !reason.asText().isBlank(), "PROPOSAL_SCHEMA");
            for (var field : FIELDS) require(node.path(field).isNull(), "PROPOSAL_SCHEMA");
            return node;
        }
        require(reasons.isEmpty() && "RUB".equals(node.path("currency").textValue()), "PROPOSAL_SCHEMA");
        for (var field : List.of("base_fee", "overage_price"))
            require(node.path(field).isTextual() && node.get(field).asText().matches("[0-9]{1,17}\\.[0-9]{2}"),
                    "PROPOSAL_SCHEMA");
        var qty = node.path("included_qty");
        require(qty.isIntegralNumber() && qty.canConvertToLong() && qty.longValue() >= 0, "PROPOSAL_SCHEMA");
        try {
            var from = LocalDate.parse(node.path("effective_from").asText());
            var until = LocalDate.parse(node.path("effective_to_exclusive").asText());
            require(from.getYear() > 0 && until.getYear() <= 9999 && from.isBefore(until), "PROPOSAL_DATES");
        } catch (DateTimeException e) {
            throw new Csv.Invalid("PROPOSAL_DATES", 0);
        }
        var missing = new HashSet<>(FIELDS);
        for (var ref : refs) {
            require(ref.isObject() && ref.size() == 3 && missing.remove(ref.path("field").textValue()),
                    "PROPOSAL_EVIDENCE");
            for (var key : List.of("source_ref", "quote"))
                require(ref.path(key).isTextual() && !ref.get(key).asText().isBlank(), "PROPOSAL_EVIDENCE");
        }
        require(missing.isEmpty(), "PROPOSAL_EVIDENCE");
        return node;
    }

    static JsonNode checked(Snapshot batch, String contract, ReconciliationEngine.Term term, Model model)
            throws IOException {
        var input = new Input(term.document(), batch.text(term.document()), contract, term.version());
        var node = validate(model.propose(input));
        if (node.path("needs_review").booleanValue()) return node;
        // A substring alone cannot substantiate the amount. Bind each field to its exact
        // clause and independently compare the proposed values to the imported version.
        var match = TEMPLATE.matcher(input.text());
        if (!match.matches() || !contract.equals(match.group(1)) || !term.version().equals(match.group(3))
                || !node.get("effective_from").asText().equals(match.group(4))
                || !node.get("effective_to_exclusive").asText().equals(match.group(5))
                || !node.get("base_fee").asText().equals(match.group(7))
                || !node.get("included_qty").asText().equals(match.group(8))
                || !node.get("overage_price").asText().equals(match.group(9)))
            return abstain("SOURCE_MISMATCH");
        for (var ref : node.get("evidence")) {
            int clause = ref.get("field").asText().startsWith("effective_") ? 2 : 6;
            if (!input.file().equals(ref.get("source_ref").asText()) || !match.group(clause).equals(ref.get("quote").asText()))
                return abstain("SOURCE_MISMATCH");
        }
        if (!term.from().toString().equals(node.get("effective_from").asText())
                || !term.until().toString().equals(node.get("effective_to_exclusive").asText())
                || term.included() != node.get("included_qty").longValue()
                || term.base().compareTo(new BigDecimal(node.get("base_fee").asText())) != 0
                || term.price().compareTo(new BigDecimal(node.get("overage_price").asText())) != 0)
            return abstain("REGISTER_MISMATCH");
        var start = batch.period().atDay(1);
        var end = start.plusMonths(1);
        if (!batch.period().equals(YearMonth.of(2026, 11)) || term.from().isAfter(start) || term.until().isBefore(end)
                || batch.accounts().get(contract).terms.stream()
                    .filter(t -> t.from().isBefore(end) && t.until().isAfter(start)).count() != 1)
            return abstain("VERSION_COVERAGE");
        return node;
    }
}
