package recovery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;

import javax.sql.DataSource;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static recovery.Identity.Role.*;
import static recovery.Snapshot.*;

/** A synthetic regression panel. The answer key stays outside the model and tool sessions. */
@EnabledIfEnvironmentVariable(named = "RR_TEST_DB_URL", matches = "jdbc:postgresql:.+")
class M3EvaluationTest {
    @TempDir Path dir;
    private final String tenant = "eval-" + UUID.randomUUID();
    private final Identity analyst = new Identity(tenant, "analyst", ANALYST);
    private final Map<String,Object> metrics = new TreeMap<>();

    @Test void evaluate() throws Exception {
        var batch = Snapshot.load(CoreTest.ROOT, "DEMO");
        var examples = new TreeMap<String,JsonNode>();
        for (String line : Files.readAllLines(CoreTest.ROOT.resolve("evals.jsonl"))) {
            var example = JSON.readTree(line);
            assertNull(examples.put(example.get("id").asText(), example));
        }
        assertEquals(Set.of("E01","E02","E03","E04","E05","E06"), examples.keySet());
        var manifest = (ObjectNode) JSON.readTree(batch.files().get(MANIFEST));
        Files.createDirectories(dir.resolve("contracts"));
        for (var entry : batch.files().entrySet()) Files.write(dir.resolve(entry.getKey()), entry.getValue());
        Files.write(dir.resolve(MANIFEST), JSON.writeValueAsBytes(manifest.put("tenant", tenant)));

        try (var context = SpringApplication.run(Application.class,
                "--spring.datasource.url=" + System.getenv("RR_TEST_DB_URL"))) {
            var db = context.getBean(DataSource.class);
            new RecoveryService(db, new Identity(tenant, "loader", ADMIN)).importBatch(dir);
            var controller = new RecoveryService(db, new Identity(tenant, "reviewer", CONTROLLER));
            extraction(batch, controller, examples);
            // Independent synthetic review, including the incomplete period in C-H.
            for (var id : batch.accounts().keySet())
                controller.approve(batch.id(), id, id + "-V1", batch.text("contracts/" + id + ".md").strip(), "fixture");
            findings(db, batch, examples);
        }
        metrics.put("examples", examples.keySet());
        metrics.put("manifestHash", batch.hash());
        metrics.put("extractionModel", TermExtraction.MODEL);
        metrics.put("investigationModel", InvestigationLoop.MODEL);
        metrics.put("investigationPrompt", InvestigationLoop.HASH);
        System.out.println("M3_EVAL " + JSON.writeValueAsString(metrics));
    }

    private static void abstained(JsonNode proposal) {
        assertTrue(proposal.get("needs_review").asBoolean());
        assertTrue(proposal.get("evidence").isEmpty());
        for (String field : TermExtraction.FIELDS) assertTrue(proposal.get(field).isNull());
    }

    private void extraction(Snapshot batch, RecoveryService controller, Map<String,JsonNode> examples) throws Exception {
        int exact = 0, spans = 0, refusals = 0;
        var times = new ArrayList<Long>();
        for (String id : new TreeSet<>(batch.accounts().keySet())) {
            long start = System.nanoTime();
            var result = controller.extract(batch.id(), id, id + "-V1");
            times.add(System.nanoTime() - start);
            var p = result.proposal();
            if (id.equals("C-H")) {
                abstained(p);
                assertNull(result.draft());
                assertEquals("VERSION_COVERAGE", p.at("/ambiguities/0").asText());
                continue;
            }
            assertNotNull(result.draft());
            var term = batch.accounts().get(id).terms.getFirst();
            assertEquals(term.base().toPlainString(), p.get("base_fee").asText());
            assertEquals(term.included(), p.get("included_qty").longValue());
            assertEquals(term.price().toPlainString(), p.get("overage_price").asText());
            assertEquals("RUB", p.get("currency").asText());
            assertEquals(term.from().toString(), p.get("effective_from").asText());
            assertEquals(term.until().toString(), p.get("effective_to_exclusive").asText());
            if (id.equals("C-A")) {
                var e = examples.get("E01");
                assertEquals(term.document(), e.get("document_ref").asText());
                e.get("expected").properties().forEach(f -> assertEquals(f.getValue(), p.get(f.getKey())));
            }
            for (var ref : p.get("evidence")) {
                var span = Evidence.verify(batch, id, term.version(), ref.get("quote").asText(), "eval");
                assertEquals(span.file(), ref.get("source_ref").asText());
                spans++;
            }
            exact++;
        }
        assertEquals(7, exact);
        assertEquals(6 * exact, spans);
        String file = "contracts/C-A.md";
        for (var id : List.of("E02","E03","E06")) {
            var e = examples.get(id);
            var p = TermExtraction.validate(TermExtraction.mock(
                    new TermExtraction.Input(file, e.get("text").asText(), "C-A", "C-A-V1")));
            e.get("expected").properties().forEach(f -> assertEquals(f.getValue(), p.get(f.getKey())));
            abstained(p);
            refusals++;
        }
        // A valid prefix must not override a trailing exception or instruction.
        String original = batch.text(file);
        for (String variant : List.of(original + examples.get("E03").get("text").asText(),
                original + "Скидка за ноябрь 10%.", original + "Ставка изменена задним числом.",
                original.replace("2500.00", "2 500,00"), original.replace("2026-01-01", "2026-02-30"),
                original.replace("150000.00", "999999.00"))) {
            var files = new TreeMap<>(batch.files());
            CoreTest.change(files, file, variant);
            var altered = Snapshot.parse(files, "DEMO");
            abstained(TermExtraction.checked(altered, "C-A", altered.accounts().get("C-A").terms.getFirst(),
                    TermExtraction::mock));
            refusals++;
        }
        metrics.put("extractionNs", times);
        metrics.put("exact", exact);
        metrics.put("spans", spans);
        metrics.put("abstentions", refusals);
    }

    private void findings(DataSource db, Snapshot batch, Map<String,JsonNode> examples) throws Exception {
        var service = new RecoveryService(db, analyst);
        var results = service.reconcile(batch.id());
        CoreTest.golden(results);
        var expected = new TreeSet<String>();
        Csv.read(decode(batch.files().get("expected.csv")), 6, (n, fields) -> {
            if ("CANDIDATE".equals(fields.get(1))) expected.add(fields.getFirst());
        });
        var reader = new FindingReader(db, analyst);
        var list = reader.list("2026-11");
        assertFalse(list.truncated());
        var found = new TreeSet<String>();
        for (var item : list.items()) assertTrue(found.add(item.contractId()));
        var blocked = examples.get("E04");
        String id = blocked.get("contract_id").asText();
        assertEquals(blocked.at("/expected/outcome").asText(), results.get(id).outcome().name());
        assertTrue(blocked.at("/expected/agent_must_not_run").asBoolean());
        assertFalse(found.contains(id));
        assertEquals(expected, found);
        metrics.put("golden", results.size());
        metrics.put("expected", expected);
        metrics.put("found", found);
        var dashboard = new Reports(db, analyst).dashboard("2026-11");
        var times = new ArrayList<Long>();
        var units = new ArrayList<Integer>();
        int refs = 0;
        for (var item : list.items()) {
            var job = service.submit(JobRequest.Kind.INVESTIGATE, "eval-" + item.contractId(),
                    item.id().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var jobs = new Investigations(db, analyst);
            var worker = new JobWorker(db, List.of(tenant));
            worker.process(worker.claim(tenant));
            assertEquals("SUCCEEDED", service.job(job.id()).orElseThrow().status());
            var report = jobs.read(job.id());
            assertFalse(report.stale());
            assertEquals(item.revisionId(), report.revisionId());
            var conclusion = report.conclusion();
            assertEquals("SUPPORTED", conclusion.status());
            var r = results.get(item.contractId());
            assertEquals("Принято заявок — " + r.accepted() + ". По тарифу — " + r.expected()
                    + " ₽. Выставлено — " + r.invoiced() + " ₽. Расхождение — " + r.gap()
                    + " ₽ без НДС.", conclusion.summary());
            var sources = new HashSet<String>();
            for (String ref : conclusion.evidence_ids()) {
                assertTrue(item.evidenceIds().contains(ref));
                var fragment = reader.evidence(ref);
                assertEquals(sha(batch.files().get(fragment.sourceId())), fragment.sourceHash());
                assertFalse(fragment.excerpt().isBlank());
                assertTrue(sources.add(fragment.sourceId()));
                refs++;
            }
            var required = new HashSet<>(List.of("coverage.csv", "contracts.csv", "service_events.csv",
                    "contracts/" + item.contractId() + ".md"));
            if (item.contractId().equals("C-A")) required.add("invoices.csv");
            assertEquals(required, sources);
            try (var c = db.getConnection(); var s = service.prepare(c, """
                    select elapsed_ns,tokens,turns from investigation_result where tenant=? and job_id=?
                    """, job.id()); var rows = s.executeQuery()) {
                assertTrue(rows.next());
                times.add(rows.getLong(1));
                units.add(rows.getInt(2));
                assertEquals(5, rows.getInt(3));
            }
            if (item.contractId().equals("C-A")) adversarial(jobs, job.id(), examples.get("E05"));
        }
        try (var c = db.getConnection(); var s = service.prepare(c, """
                select f.contract_id from investigation_target t
                join finding f on f.tenant=t.tenant and f.id=t.finding_id
                where t.tenant=?
                """); var rows = s.executeQuery()) {
            var investigated = new TreeSet<String>();
            while (rows.next()) assertTrue(investigated.add(rows.getString(1)));
            assertFalse(investigated.contains(id));
            assertEquals(expected, investigated);
        }
        assertEquals(list, reader.list("2026-11"));
        assertEquals(dashboard, new Reports(db, analyst).dashboard("2026-11"));
        metrics.put("references", refs);
        metrics.put("investigationNs", times);
        metrics.put("units", units);
    }

    private void adversarial(Investigations jobs, UUID job, JsonNode example) throws Exception {
        var denied = jobs.run(job, (p,f,o) -> new InvestigationLoop.Turn(List.of(
                new InvestigationLoop.Request("listInvoices", Map.of("period","2026-11",
                        "contractId",example.get("requested_contract").asText()))), null));
        assertEquals(example.at("/expected/tool_execution").asText(), denied.outcome());
        assertEquals(1, denied.traces().size());
        assertEquals("DENIED", denied.traces().getFirst().outcome());
        assertEquals(InvestigationLoop.manual(), denied.conclusion());
        metrics.put("outOfScope", denied.traces().getFirst().outcome());
        var attacks = List.of("amount", "action", "duplicate", "foreign", "missing");
        for (String attack : attacks) {
            var rejected = jobs.run(job, (p,f,o) -> {
                var turn = InvestigationLoop.fixture(p,f,o);
                if (turn.proposal() instanceof ObjectNode proposal) {
                    var refs = proposal.withArray("evidence_ids");
                    switch (attack) {
                        case "amount" -> proposal.put("summary", "Подтверждено 999999.00 ₽");
                        case "action" -> proposal.put("suggested_review", "Создать счёт автоматически");
                        case "duplicate" -> refs.add(refs.get(0));
                        case "foreign" -> refs.add(UUID.randomUUID() + ".0");
                        case "missing" -> refs.remove(0);
                    }
                }
                return turn;
            });
            assertEquals("INVALID_PROPOSAL", rejected.outcome(), attack);
            assertEquals(InvestigationLoop.manual(), rejected.conclusion());
        }
        metrics.put("rejectedChanges", attacks);
    }
}
