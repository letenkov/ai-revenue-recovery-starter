package recovery;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static recovery.Snapshot.*;
import static recovery.TermExtraction.*;

class TermExtractionTest {
    private static final String FILE = "contracts/C-A.md";

    @Test void extractionEvalsAndContract() throws Exception {
        // The narrow validator must be reviewed on every change to the checked-in schema.
        var schema = Files.readAllBytes(Path.of("../contracts/contract-term.schema.json"));
        assertEquals("feaad1964b151bdfacafd3671d98e45d747f0afe68bb17fba60692aa4dc56c43", sha(schema));
        var batch = Snapshot.load(CoreTest.ROOT, "DEMO");
        var seen = new HashSet<String>();
        for (var line : Files.readAllLines(CoreTest.ROOT.resolve("evals.jsonl"))) {
            var example = JSON.readTree(line);
            if (!"extraction".equals(example.path("task").asText())) continue;
            String text = example.has("text") ? example.get("text").asText() : batch.text(example.get("document_ref").asText());
            var result = validate(mock(new Input(FILE, text, "C-A", "C-A-V1")));
            example.get("expected").fields().forEachRemaining(e -> assertEquals(e.getValue(), result.get(e.getKey())));
            for (var key : JSON.readTree(schema).get("required")) assertTrue(result.has(key.asText()));
            seen.add(example.get("id").asText());
        }
        assertEquals(Set.of("E01", "E02", "E03", "E06"), seen);
    }

    @Test void malformedProposalsFailClosed() throws Exception {
        var batch = Snapshot.load(CoreTest.ROOT, "DEMO");
        var valid = (ObjectNode)validate(mock(new Input(FILE, batch.text(FILE), "C-A", "C-A-V1")));
        for (var bad : List.of(valid.deepCopy().put("approved", true), valid.deepCopy().put("base_fee", 1),
                valid.deepCopy().put("currency", "USD"), valid.deepCopy().put("included_qty", -1),
                valid.deepCopy().put("overage_price", "1.1"), valid.deepCopy().put("needs_review", true),
                valid.deepCopy().put("effective_from", "2026-02-30"), valid.deepCopy().without("currency")))
            assertThrows(Csv.Invalid.class, () -> validate(JSON.writeValueAsBytes(bad)));
        for (String invalid : List.of("{}", "{\"a\":1,\"a\":2}", "null", valid + " {}"))
            assertThrows(Csv.Invalid.class, () -> validate(invalid.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThrows(Csv.Invalid.class, () -> validate(new byte[16385]));
    }

    @Test void wrongQuoteFileValueOrRegisterCannotYieldDraft() throws Exception {
        var batch = Snapshot.load(CoreTest.ROOT, "DEMO");
        var term = batch.accounts().get("C-A").terms.getFirst();
        var valid = (ObjectNode)checked(batch, "C-A", term, TermExtraction::mock);
        assertFalse(valid.get("needs_review").asBoolean());
        assertEquals("2026-01-01", valid.get("effective_from").asText());
        assertEquals("2027-01-01", valid.get("effective_to_exclusive").asText());
        for (String field : List.of("quote", "source_ref", "base_fee")) {
            var bad = valid.deepCopy();
            if (field.equals("base_fee")) bad.put(field, "123.00");
            else ((ObjectNode)bad.get("evidence").get(0)).put(field, "invented");
            var result = checked(batch, "C-A", term, input -> JSON.writeValueAsBytes(bad));
            assertEquals("SOURCE_MISMATCH", result.get("ambiguities").get(0).asText());
            assertTrue(result.get("base_fee").isNull());
        }
        var duplicate = valid.deepCopy();
        ((ObjectNode)duplicate.get("evidence").get(0)).put("field", "currency");
        assertThrows(Csv.Invalid.class, () -> validate(JSON.writeValueAsBytes(duplicate)));
        CoreTest.change(batch.files(), FILE, batch.text(FILE).replace("150000.00", "100000.00"));
        var result = checked(batch, "C-A", term, TermExtraction::mock);
        assertEquals("REGISTER_MISMATCH", result.get("ambiguities").get(0).asText());
    }
}
