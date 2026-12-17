package recovery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import javax.sql.DataSource;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static recovery.Snapshot.*;

class JobApiTest {
    @TempDir Path dir;

    private static String account(String token, String tenant, String role) throws Exception {
        return JSON.writeValueAsString(Map.of("sha256", sha(token.getBytes(StandardCharsets.UTF_8)),
                "tenant", tenant, "actor", "local-" + role, "role", role));
    }

    @Test void rejectAmbiguousAccounts() throws Exception {
        String token = UUID.randomUUID().toString();
        String a = account(token, "DEMO", "ADMIN");
        String b = account(token, "OTHER", "AUDITOR");
        assertThrows(IllegalArgumentException.class, () -> LocalApi.accounts("[" + a + "," + b + "]"));
        assertThrows(IllegalArgumentException.class, () -> LocalApi.accounts("[]"));
    }

    private HttpClient client;
    private String base;
    private final String tenant = "synthetic-" + UUID.randomUUID();

    private static void checkSecurityHeaders(HttpResponse<?> response) {
        var headers = response.headers();
        assertTrue(headers.firstValue("content-security-policy").orElseThrow().contains("default-src 'self'"));
        assertTrue(headers.firstValue("cache-control").orElseThrow().contains("no-store"));
        assertEquals("nosniff", headers.firstValue("x-content-type-options").orElseThrow());
    }

    private JsonNode get(String path, String auth, int status) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10))
                .header("X-Tenant", tenant).header("X-Role", "ADMIN").header("X-Actor", "spoof");
        if (auth != null) request.header("Authorization", auth);
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        checkSecurityHeaders(response);
        assertTrue(response.headers().firstValue("set-cookie").isEmpty());
        if (status == 401) assertEquals("Bearer", response.headers().firstValue("www-authenticate").orElseThrow());
        var data = JSON.readTree(response.body());
        if (status == 200 && (!path.startsWith("jobs/") || path.endsWith("/investigation"))) return data;
        assertEquals(3, data.size());
        UUID.fromString(data.get("correlationId").asText());
        if (status != 200) {
            assertEquals(Map.of(401, "UNAUTHORIZED", 403, "FORBIDDEN", 404, "NOT_FOUND", 422, "VALIDATION_ERROR").get(status),
                    data.get("code").asText());
            assertTrue(data.get("message").isTextual());
        }
        return data;
    }

    private static byte[] multipart(Map<String,byte[]> files) throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        bytes.write(("--rr-boundary\r\nContent-Disposition: form-data; name=\"snapshot\"; filename=\"data.zip\"\r\n"
                + "Content-Type: application/zip\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        try (var zip = new java.util.zip.ZipOutputStream(bytes)) {
            for (var entry : files.entrySet()) {
                zip.putNextEntry(new java.util.zip.ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        bytes.write("\r\n--rr-boundary--\r\n".getBytes(StandardCharsets.UTF_8));
        return bytes.toByteArray();
    }

    private JsonNode post(String path, String token, String key, byte[] body, int expected) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", path.equals("imports") ? "multipart/form-data; boundary=rr-boundary" :
                        "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (key != null) request.header("Idempotency-Key", key);
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), response.body());
        checkSecurityHeaders(response);
        var data = JSON.readTree(response.body());
        if (expected == 200 && (path.endsWith("/review") || path.endsWith("/recoveries"))) {
            assertEquals(9, data.size());
            return data;
        }
        if (expected == 200) {
            assertEquals(2, data.size());
            assertEquals("APPROVED", data.path("status").asText());
            return data;
        }
        assertEquals(3, data.size());
        UUID.fromString(data.get("correlationId").asText());
        if (expected == 202) assertEquals(data.get("id"), data.get("correlationId"));
        else assertTrue(data.has("code") && data.has("message"));
        return data;
    }

    private void awaitJob(String id, String token, String expected) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        do {
            var job = get("jobs/" + id, "Bearer " + token, 200);
            String state = job.get("status").asText();
            if (!Set.of("PENDING", "RUNNING").contains(state)) {
                assertEquals(expected, state);
                return;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < end);
        fail("Job did not finish");
    }

    private void exerciseQueue(DataSource db, Map<String,byte[]> files, String admin, String analyst,
                               String auditor, String other) throws Exception {
        var manifest = (ObjectNode) JSON.readTree(files.get(MANIFEST));
        files.put(MANIFEST, JSON.writeValueAsBytes(manifest.put("snapshot_id", "web")));
        byte[] zip = multipart(files);
        post("imports", null, "upload", zip, 401);
        post("imports", analyst, "upload", zip, 403);
        post("imports", admin, null, zip, 422);
        String id = post("imports", admin, "upload", zip, 202).get("id").asText();
        assertEquals(id, post("imports", admin, "upload", zip, 202).get("id").asText());
        byte[] bad = multipart(Map.of("../bad", new byte[]{1}));
        post("imports", admin, "upload", bad, 409);
        awaitJob(id, admin, "SUCCEEDED");
        get("jobs/" + id, "Bearer " + other, 404);
        String failed = post("imports", admin, "invalid", bad, 202).get("id").asText();
        awaitJob(failed, auditor, "FAILED");
        String foreign = post("imports", other, "upload", zip, 202).get("id").asText();
        assertNotEquals(id, foreign);
        awaitJob(foreign, other, "FAILED");

        var controller = new RecoveryService(db, new Identity(tenant, "reviewer", Identity.Role.CONTROLLER));
        controller.approve("web", "C-A", "C-A-V1", decode(files.get("contracts/C-A.md")), "Synthetic review");
        byte[] run = JSON.writeValueAsBytes(Map.of("period", "2026-11", "snapshotId", "web"));
        post("runs", admin, "compute", run, 403);
        post("runs", analyst, "compute", "{}".getBytes(StandardCharsets.UTF_8), 422);
        post("runs", analyst, "compute", JSON.writeValueAsBytes(new JobRequest.Run("2026-11", "absent")), 404);
        byte[] mismatch = JSON.writeValueAsBytes(new JobRequest.Run("2026-12", "web"));
        post("runs", analyst, "compute", mismatch, 422);
        String runId = post("runs", analyst, "compute", run, 202).get("id").asText();
        awaitJob(runId, analyst, "SUCCEEDED");
        get("jobs/" + runId, "Bearer " + admin, 403);
        get("jobs/" + runId, "Bearer " + auditor, 200);
        post("runs", analyst, "compute", mismatch, 409);
        var replay = post("runs", analyst, "compute", run, 202);
        assertEquals(runId, replay.get("id").asText());
        assertEquals("SUCCEEDED", replay.get("status").asText());
        try (var connection = db.getConnection(); var query = connection.prepareStatement("""
                select count(*),sum(gap) from calculation
                where tenant=? and snapshot_id='web' and outcome='CANDIDATE'
                """)) {
            query.setString(1, tenant);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
                assertEquals("117500.00", rows.getBigDecimal(2).toPlainString());
            }
        }
    }

    private static final String NOVEMBER = "findings?period=2026-11";

    private static final String DASH = "dashboard?period=2026-11";

    private void totals(String token, String potential, String confirmed, String recovered, int blocked) throws Exception {
        var expected = JSON.createObjectNode().put("period", "2026-11").put("potential", potential)
                .put("confirmed", confirmed).put("recovered", recovered).put("blockedCount", blocked);
        assertEquals(expected, get(DASH, "Bearer " + token, 200));
    }

    private JsonNode exerciseFindings(String analyst, String reviewer, String auditor,
                                      String admin, String foreign, Map<String,byte[]> files) throws Exception {
        String auth = "Bearer " + analyst;
        get(DASH, null, 401);
        get(DASH, "Bearer " + admin, 403);
        for (String invalid : List.of("dashboard", "dashboard?period=2026-00", DASH + "&period=2026-11",
                DASH + "&tenant=other")) get(invalid, auth, 422);
        totals(foreign, "0.00", "0.00", "0.00", 0);
        totals(analyst, "117500.00", "0.00", "0.00", 7);
        get(NOVEMBER, null, 401);
        get(NOVEMBER, "Bearer " + admin, 403);
        for (String invalid : List.of("findings", "findings?period=2026-13", NOVEMBER + "&period=2026-11",
                NOVEMBER + "&tenant=other")) get(invalid, auth, 422);
        assertTrue(get("findings?period=2026-12", auth, 200).get("items").isEmpty());
        assertTrue(get(NOVEMBER, "Bearer " + foreign, 200).get("items").isEmpty());
        var list = get(NOVEMBER, auth, 200);
        assertEquals(2, list.size());
        assertFalse(list.get("truncated").booleanValue());
        assertEquals(1, list.get("items").size());
        var item = list.get("items").get(0);
        assertEquals(9, item.size());
        assertEquals("C-A", item.get("contractId").asText());
        assertEquals("2026-11", item.get("period").asText());
        assertEquals("CANDIDATE", item.get("status").asText());
        assertEquals("RUB", item.get("currency").asText());
        assertTrue(item.get("potential").isTextual());
        assertEquals("117500.00", item.get("potential").asText());
        assertEquals(0, item.get("rowVersion").longValue());
        String card = "findings/" + item.get("id").asText();
        String overview = "overview?period=2026-11";
        String breakdown = card + "/breakdown?revisionId=" + item.get("revisionId").asText();
        for (String path : List.of(overview, breakdown)) {
            get(path, null, 401);
            get(path, "Bearer " + admin, 403);
            get(path + "&tenant=other", auth, 422);
        }
        for (String suffix : List.of("&offset=-1", "&status=INVALID", "&q=x&q=y"))
            get(overview + suffix, auth, 422);
        var outside = get(overview, "Bearer " + foreign, 200);
        assertTrue(outside.get("blocks").isEmpty());
        assertTrue(outside.at("/findings/items").isEmpty());
        get(breakdown, "Bearer " + foreign, 404);
        get(card + "/breakdown?revisionId=" + UUID.randomUUID(), auth, 404);
        for (String role : List.of(analyst, reviewer, auditor)) {
            var view = get(overview, "Bearer " + role, 200);
            assertEquals(list, view.get("findings"));
            assertEquals(7, view.at("/dashboard/blockedCount").asInt());
            int blocked = 0;
            for (var block : view.get("blocks")) blocked += block.get("count").asInt();
            assertEquals(7, blocked);
            var amounts = get(breakdown, "Bearer " + role, 200);
            assertEquals("267500.00", amounts.get("expected").asText());
            assertEquals("150000.00", amounts.get("invoiced").asText());
            assertEquals(item.get("evidenceIds").size(), amounts.get("sources").size());
            assertEquals("contracts/C-A.md", amounts.get("sources").get(amounts.get("sources").size()-1).asText());
        }
        var start = card + "/investigations";
        for (String token : List.of(admin, auditor, reviewer)) post(start, token, "agent", new byte[0], 403);
        post(start, analyst, null, new byte[0], 422);
        post(start, analyst, "agent", "{\"tenant\":\"outside\"}".getBytes(), 422);
        var job = post(start, analyst, "agent", new byte[0], 202).get("id").asText();
        awaitJob(job, analyst, "SUCCEEDED");
        assertEquals(job, post(start, analyst, "agent", new byte[0], 202).get("id").asText());
        var result = "jobs/" + job + "/investigation";
        var report = get(result, auth, 200);
        assertEquals("SUPPORTED", report.at("/conclusion/status").asText());
        assertEquals(item.get("revisionId"), report.get("revisionId"));
        assertEquals(report, get(result, "Bearer " + auditor, 200));
        get(result, "Bearer " + reviewer, 403);
        get(result, "Bearer " + admin, 403);
        totals(analyst, "117500.00", "0.00", "0.00", 7);
        assertEquals(item, get(card, "Bearer " + reviewer, 200));
        get(card, "Bearer " + foreign, 404);
        get(card, "Bearer " + admin, 403);
        get("findings/invalid", auth, 404);
        get(card + "?revisionId=unknown", auth, 422);
        get("evidence/invalid", auth, 404);
        get("evidence/" + item.get("revisionId").asText() + ".999", auth, 404);
        var sources = new HashSet<String>();
        for (var id : item.get("evidenceIds")) {
            String path = "evidence/" + id.asText();
            get(path, "Bearer " + foreign, 404);
            get(path, "Bearer " + admin, 403);
            var proof = get(path, "Bearer " + auditor, 200);
            assertEquals(5, proof.size());
            assertEquals(id, proof.get("id"));
            String file = proof.get("sourceId").asText();
            sources.add(file);
            assertEquals(sha(files.get(file)), proof.get("sourceHash").asText());
            if (file.equals("service_events.csv")) {
                assertEquals("row:2", proof.get("locator").asText());
                assertEquals("S-A,C-A,2026-11,147,ACCEPTED", proof.get("excerpt").asText());
            }
            if (file.endsWith(".md")) {
                assertEquals("offset:0", proof.get("locator").asText());
                assertEquals(decode(files.get(file)), proof.get("excerpt").asText());
            }
        }
        assertTrue(sources.containsAll(List.of("contracts/C-A.md", "service_events.csv", "contracts.csv",
                "coverage.csv", "invoices.csv")));
        return item;
    }

    private static byte[] reviewBody(long version, String amount) throws Exception {
        return JSON.writeValueAsBytes(Map.of("decision", "CONFIRM", "expectedVersion", version,
                "confirmedAmount", amount, "reason", "Synthetic invoice review"));
    }

    private void exerciseReview(JsonNode old, String reviewer, String analyst, String auditor,
                                String admin, String foreign) throws Exception {
        String card = "findings/" + old.get("id").asText();
        String path = card + "/review";
        String auth = "Bearer " + reviewer;
        var before = get(card, auth, 200);
        long version = before.get("rowVersion").longValue();
        byte[] body = reviewBody(version, "100000.01");
        post(path, null, null, body, 401);
        for (String token : List.of(admin, auditor, analyst)) post(path, token, null, body, 403);
        post(path, foreign, null, body, 404);
        post("findings/" + UUID.randomUUID() + "/review", reviewer, null, body, 404);
        post(path, reviewer, null, reviewBody(old.get("rowVersion").longValue(), "1.00"), 409);
        for (String amount : List.of("117500.01", "-1.00", "1.000", "1", "1e2"))
            post(path, reviewer, null, reviewBody(version, amount), 422);
        var invalid = (ObjectNode) JSON.readTree(body);
        post(path, reviewer, null, JSON.writeValueAsBytes(invalid.put("tenant", tenant)), 422);
        invalid.remove("tenant");
        post(path, reviewer, null, JSON.writeValueAsBytes(invalid.put("reason", "   ")), 422);
        assertEquals(before, get(card, auth, 200));

        var after = post(path, reviewer, null, body, 200);
        assertEquals("CONFIRMED", after.get("status").asText());
        totals(reviewer, "0.00", "100000.01", "0.00", 6);
        assertEquals(version + 1, after.get("rowVersion").longValue());
        for (String field : List.of("id", "revisionId", "evidenceIds", "potential"))
            assertEquals(before.get(field), after.get(field));
        assertEquals(after, get(card, "Bearer " + auditor, 200));
        assertEquals(after, get(NOVEMBER, "Bearer " + analyst, 200).get("items").get(0));
        post(path, reviewer, null, body, 409);
        post(path, reviewer, null, reviewBody(version + 1, "1.00"), 409);
    }

    private static byte[] allocation(String payment, String allocation, String amount, long version) throws Exception {
        return JSON.writeValueAsBytes(Map.of("paymentId", payment, "allocationId", allocation,
                "amount", amount, "expectedVersion", version, "reason", "Verified supplementary invoice"));
    }

    private void exerciseRecoveries(Map<String,byte[]> files, JsonNode old, String controller, String admin,
                                    String analyst, String auditor, String foreign) throws Exception {
        String card = "findings/" + old.get("id").asText();
        String path = card + "/recoveries";
        var before = get(card, "Bearer " + controller, 200);
        long version = before.get("rowVersion").longValue();
        byte[] first = allocation("extra-1", "part-1", "60000.00", version);
        post(path, null, "one", first, 401);
        for (String token : List.of(admin, analyst, auditor)) post(path, token, "one", first, 403);
        post(path, foreign, "one", first, 404);
        post(path, controller, null, first, 422);
        post(path, controller, "one", first, 404);
        post(path, controller, "base", allocation("P-A", "base", "1.00", version), 422);

        CoreTest.change(files, "invoices.csv", decode(files.get("invoices.csv")).stripTrailing()
                + "\nI-extra,C-A,2026-11,100000.01,ACTIVE\n");
        CoreTest.change(files, "payments.csv", decode(files.get("payments.csv")).stripTrailing()
                + "\nextra-1,I-extra,60000.00,2026-12-15\nextra-2,I-extra,40000.01,2026-12-15"
                + "\nwrong,I-B,20.00,2026-12-15\nfuture,I-extra,10.00,2026-12-16\n");
        var manifest = (ObjectNode) JSON.readTree(files.get(MANIFEST));
        files.put(MANIFEST, JSON.writeValueAsBytes(manifest.put("snapshot_id", "receipts")));
        var job = post("imports", admin, "receipts", multipart(files), 202);
        awaitJob(job.get("id").asText(), admin, "SUCCEEDED");

        for (String payment : List.of("wrong", "future", "P-A"))
            post(path, controller, payment, allocation(payment, payment, "1.00", version), 422);
        post(path, controller, "over", allocation("extra-1", "over", "60000.01", version), 422);
        assertEquals(before, get(card, "Bearer " + controller, 200));
        var partial = post(path, controller, "one", first, 200);
        assertEquals("PARTIALLY_RECOVERED", partial.get("status").asText());
        totals(analyst, "0.00", "100000.01", "60000.00", 6);
        assertEquals(version + 1, partial.get("rowVersion").asLong());
        assertEquals(partial, post(path, controller, "one", first, 200));
        post(path, controller, "one", allocation("extra-1", "part-1", "1.00", version), 409);
        post(path, controller, "stale", first, 409);
        post(path, controller, "dup", allocation("extra-2", "part-1", "1.00", version + 1), 409);
        post(path, controller, "reuse", allocation("extra-1", "again", "0.01", version + 1), 422);
        post(path, controller, "limit", allocation("extra-2", "part-2", "40000.02", version + 1), 422);
        var full = post(path, controller, "two", allocation("extra-2", "part-2", "40000.01", version + 1), 200);
        assertEquals("RECOVERED", full.get("status").asText());
        assertEquals(version + 2, full.get("rowVersion").asLong());
        for (String field : List.of("id", "revisionId", "evidenceIds", "potential"))
            assertEquals(before.get(field), full.get(field));
        assertEquals(partial, post(path, controller, "one", first, 200));
        assertEquals(full, get(card, "Bearer " + auditor, 200));
        totals(auditor, "0.00", "100000.01", "100000.01", 6);
        assertEquals(full, get(NOVEMBER, "Bearer " + analyst, 200).get("items").get(0));
    }

    private void checkRevision(JsonNode old, String analyst) throws Exception {
        String auth = "Bearer " + analyst;
        var current = get("findings/" + old.get("id").asText(), auth, 200);
        assertEquals(old.get("id"), current.get("id"));
        assertNotEquals(old.get("revisionId"), current.get("revisionId"));
        assertEquals(2, current.get("rowVersion").longValue());
        var ids = current.get("evidenceIds");
        var proof = get("evidence/" + ids.get(ids.size() - 1).asText(), auth, 200);
        assertEquals("contracts/C-A.pdf", proof.get("sourceId").asText());
        assertEquals(ContractTextTest.PRICE, proof.get("excerpt").asText());
        assertTrue(proof.get("locator").asText().startsWith("page:2:offset:"));
        var prior = old.get("evidenceIds");
        var original = get("evidence/" + prior.get(prior.size() - 1).asText(), auth, 200);
        assertEquals("contracts/C-A.md", original.get("sourceId").asText());
        assertEquals(Files.readString(CoreTest.ROOT.resolve("contracts/C-A.md")), original.get("excerpt").asText());
    }

    private void exerciseDocuments(DataSource db, Map<String,byte[]> files, String admin,
                                   String reviewer, String foreign, JsonNode old) throws Exception {
        var manifest = (ObjectNode) JSON.readTree(files.get(MANIFEST));
        String csv = decode(files.get("contracts.csv"));
        for (String id : List.of("C-A", "C-B", "C-C")) {
            String prefix = "contracts/" + id;
            String name = prefix + (id.equals("C-B") ? ".docx" : ".pdf");
            csv = csv.replace(prefix + ".md", name);
            files.remove(prefix + ".md");
            files.put(name, switch (id) {
                case "C-A" -> ContractTextTest.pdf("Contract", ContractTextTest.PRICE);
                case "C-B" -> ContractTextTest.docx(ContractTextTest.BODY);
                default -> ContractTextTest.pdf("");
            });
        }
        files.put("contracts.csv", csv.getBytes(StandardCharsets.UTF_8));
        var hashes = manifest.put("snapshot_id", "documents").putObject("files");
        files.remove(MANIFEST);
        files.forEach((name, content) -> hashes.put(name, sha(content)));
        files.put(MANIFEST, JSON.writeValueAsBytes(manifest));
        var job = post("imports", admin, "documents", multipart(files), 202);
        awaitJob(job.get("id").asText(), admin, "SUCCEEDED");

        var controller = new RecoveryService(db, new Identity(tenant, "local-CONTROLLER", Identity.Role.CONTROLLER));
        var analyst = new RecoveryService(db, new Identity(tenant, "analyst", Identity.Role.ANALYST));
        var before = analyst.reconcile("documents");
        totals(reviewer, "0.00", "0.00", "0.00", 8);
        assertTrue(get(NOVEMBER, "Bearer " + reviewer, 200).get("items").isEmpty());
        get("findings/" + old.get("id").asText(), "Bearer " + reviewer, 404);
        assertEquals("TERM_NOT_APPROVED", before.get("C-A").reason());
        assertEquals("VERSION_NOT_FULL_PERIOD", before.get("C-H").reason());
        assertEquals("BLOCKED", before.get("C-C").outcome().name());
        assertThrows(Csv.Invalid.class, () -> controller.draft("documents", "C-C", "C-C-V1", "text"));
        assertThrows(Csv.Invalid.class, () -> controller.draft("documents", "C-A", "C-A-V2", ContractTextTest.PRICE));
        assertThrows(Csv.Invalid.class, () -> controller.draft("documents", "C-A", "C-A-V1", "RUB"));
        assertThrows(SecurityException.class, () -> analyst.draft("documents", "C-A", "C-A-V1", "Contract"));
        var word = controller.inspect("documents", "C-B", "C-B-V1");
        assertEquals(sha(files.get("contracts/C-B.docx")), word.hash());
        assertEquals("Условия", word.segments().getFirst());
        assertThrows(Csv.Invalid.class, () -> controller.draft("documents", "C-B", "C-B-V1", word.text()));
        var wordDraft = controller.draft("documents", "C-B", "C-B-V1", "150000.00 RUB");
        assertEquals("paragraph:2", wordDraft.source().locator());
        controller.approveDraft(wordDraft.termId(), 0, "Synthetic Word review");

        var draft = controller.draft("documents", "C-A", "C-A-V1", ContractTextTest.PRICE);
        assertEquals("page:2", draft.source().locator());
        String path = "contract-terms/" + draft.termId() + "/approval";
        String auth = "Bearer " + reviewer;
        get(path, null, 401);
        get(path, "Bearer " + admin, 403);
        get(path, "Bearer " + foreign, 404);
        get(path + "?tenant=other", auth, 422);
        get("contract-terms/bad/approval", auth, 404);
        var pending = get(path, auth, 200);
        assertEquals("PENDING", pending.get("status").asText());
        assertEquals("documents", pending.get("snapshotId").asText());
        assertEquals("2026-11", pending.get("period").asText());
        assertEquals("C-A", pending.get("contractId").asText());
        assertEquals("C-A-V1", pending.get("versionId").asText());
        assertEquals(ContractTextTest.PRICE, pending.get("quote").asText());
        var colleague = new RecoveryService(db, new Identity(tenant, "colleague", Identity.Role.CONTROLLER));
        assertEquals("NOT_FOUND", assertThrows(Csv.Invalid.class, () -> colleague.approvalStatus(draft.termId())).code);
        var body = JSON.writeValueAsBytes(Map.of("expectedVersion", 0, "reason", "Synthetic review"));
        post(path, null, null, body, 401);
        post(path, admin, null, body, 403);
        post(path, foreign, null, body, 404);
        post(path, reviewer, null, JSON.writeValueAsBytes(Map.of("expectedVersion", 1, "reason", "stale")), 409);
        post(path, reviewer, null, JSON.writeValueAsBytes(Map.of("expectedVersion", 0, "reason", " ")), 422);
        post(path, reviewer, null, JSON.writeValueAsBytes(Map.of("expectedVersion", 0, "reason", "x", "quote", "y")), 422);
        assertEquals(draft.termId().toString(), post(path, reviewer, null, body, 200).get("termId").asText());
        post(path, reviewer, null, body, 409);
        assertEquals("APPROVED", get(path, auth, 200).get("status").asText());
        var copy = controller.draft("documents", "C-A", "C-A-V1", ContractTextTest.PRICE);
        assertEquals("APPROVED", get("contract-terms/" + copy.termId() + "/approval", auth, 200).get("status").asText());
        assertEquals("117500.00", analyst.reconcile("documents").get("C-A").gap().toPlainString());
        try (var c = db.getConnection(); var query = c.prepareStatement("""
                select evidence->'terms'->'C-A-V1'->>'locator' from calculation
                where tenant=? and snapshot_id='documents' and contract_id='C-A' and outcome='CANDIDATE'
                """)) {
            query.setString(1, tenant);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("page:2", rows.getString(1));
            }
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RR_TEST_DB_URL", matches = "jdbc:postgresql:.+")
    void httpsJobIsScopedToAuthenticatedTenant() throws Exception {
        var key = dir.resolve("test.p12");
        String password = UUID.randomUUID().toString();
        var keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        var process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "local",
                "-keystore", key.toString(), "-storepass", password, "-storetype", "PKCS12",
                "-keyalg", "RSA", "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1",
                "-validity", "1").inheritIO().start();
        assertEquals(0, process.waitFor());
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(KeyStore.getInstance(key.toFile(), password.toCharArray()));
        var ssl = SSLContext.getInstance("TLS");
        ssl.init(null, trust.getTrustManagers(), null);
        client = HttpClient.newBuilder().sslContext(ssl).build();

        String admin = UUID.randomUUID().toString(), auditor = UUID.randomUUID().toString();
        String analyst = UUID.randomUUID().toString(), other = UUID.randomUUID().toString();
        String reviewer = UUID.randomUUID().toString(), foreign = UUID.randomUUID().toString();
        String accounts = "[" + String.join(",", account(admin, tenant, "ADMIN"),
                account(auditor, tenant, "AUDITOR"), account(analyst, tenant, "ANALYST"),
                account(reviewer, tenant, "CONTROLLER"), account(foreign, "other-" + tenant, "CONTROLLER"),
                account(other, "other-" + tenant, "ADMIN")) + "]";
        try (var context = SpringApplication.run(Application.class,
                "--spring.main.web-application-type=servlet", "--server.address=127.0.0.1", "--server.port=0",
                "--server.ssl.enabled=true", "--server.ssl.key-store=" + key.toUri(),
                "--server.ssl.key-store-password=" + password, "--RR_API_IDENTITIES=" + accounts,
                "--spring.datasource.url=" + System.getenv("RR_TEST_DB_URL"))) {
            int port = ((ServletWebServerApplicationContext) context).getWebServer().getPort();
            base = "https://127.0.0.1:" + port + "/api/v1/";
            var db = context.getBean(DataSource.class);
            var service = new RecoveryService(db, new Identity(tenant, "importer", Identity.Role.ADMIN));
            var files = Snapshot.load(CoreTest.ROOT, "DEMO").files();
            ObjectNode manifest = (ObjectNode) JSON.readTree(files.get(MANIFEST));
            files.put(MANIFEST, JSON.writeValueAsBytes(manifest.put("tenant", tenant)));
            Files.createDirectories(dir.resolve("contracts"));
            for (var entry : files.entrySet()) Files.write(dir.resolve(entry.getKey()), entry.getValue());
            UUID job = service.importBatch(dir);
            String path = "jobs/" + job;
            get(path, null, 401);
            get(path, "Bearer " + UUID.randomUUID(), 401);
            get(path + "?access_token=" + admin, null, 401);
            get(path, "Basic ZGVtbw==", 401);
            get(path, "Bearer " + analyst, 403);
            get(path, "Bearer " + other, 404);
            get("jobs/" + UUID.randomUUID(), "Bearer " + admin, 404);
            get("jobs/invalid", "Bearer " + admin, 404);
            get("dashboard", "Bearer " + admin, 403);
            for (String token : List.of(admin, auditor)) {
                var jobBody = get(path, "Bearer " + token, 200);
                assertEquals(job.toString(), jobBody.get("id").asText());
                assertEquals(job.toString(), jobBody.get("correlationId").asText());
                assertEquals("SUCCEEDED", jobBody.get("status").asText());
            }
            get(path, null, 401);
            exerciseQueue(db, files, admin, analyst, auditor, other);
            var old = exerciseFindings(analyst, reviewer, auditor, admin, foreign, files);
            var reports = new Reports(db, new Identity(tenant, "observer", Identity.Role.AUDITOR));
            String finding = old.get("id").asText(), revision = old.get("revisionId").asText();
            var original = reports.export(finding, revision);
            assertEquals("web", original.snapshotId());
            assertEquals("117500.00", original.potential());
            assertEquals(147, original.accepted());
            assertEquals("267500.00", original.expected());
            assertEquals("150000.00", original.invoiced());
            assertEquals(old.get("evidenceIds").size(), original.evidence().size());
            assertEquals("contracts/C-A.md", original.evidence().getLast().sourceId());
            exerciseDocuments(db, files, admin, reviewer, foreign, old);
            checkRevision(old, analyst);
            exerciseReview(old, reviewer, analyst, auditor, admin, foreign);
            exerciseRecoveries(files, old, reviewer, admin, analyst, auditor, foreign);
            assertArrayEquals(JSON.writeValueAsBytes(original), JSON.writeValueAsBytes(reports.export(finding, revision)));
            String revised = get("findings/" + finding, "Bearer " + analyst, 200).get("revisionId").asText();
            var pdf = reports.export(finding, revised).evidence().getLast();
            assertEquals(ContractTextTest.PRICE, pdf.excerpt());
            assertTrue(pdf.locator().startsWith("page:2:offset:"));
            try (var c = db.getConnection(); var query = c.prepareStatement("""
                    select distinct actor from audit_event where tenant=?
                    and correlation_id=? and action='JOB_READ' order by actor
                    """)) {
                query.setString(1, tenant);
                query.setObject(2, job);
                try (var rows = query.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals("local-ADMIN", rows.getString(1));
                    assertTrue(rows.next());
                    assertEquals("local-AUDITOR", rows.getString(1));
                    assertFalse(rows.next());
                }
            }
        }
    }
}
