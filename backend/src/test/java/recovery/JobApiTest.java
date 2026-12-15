package recovery;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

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

    private JsonNode get(String path, String auth, int status) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10))
                .header("X-Tenant", tenant).header("X-Role", "ADMIN").header("X-Actor", "spoof");
        if (auth != null) request.header("Authorization", auth);
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("set-cookie").isEmpty());
        if (status == 401) assertEquals("Bearer", response.headers().firstValue("www-authenticate").orElseThrow());
        var data = JSON.readTree(response.body());
        assertEquals(3, data.size());
        UUID.fromString(data.get("correlationId").asText());
        if (status != 200) {
            assertEquals(Map.of(401, "UNAUTHORIZED", 403, "FORBIDDEN", 404, "NOT_FOUND").get(status),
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
                .header("Content-Type", path.equals("runs") ? "application/json" :
                        "multipart/form-data; boundary=rr-boundary")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (key != null) request.header("Idempotency-Key", key);
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), response.body());
        var data = JSON.readTree(response.body());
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
        String accounts = "[" + String.join(",", account(admin, tenant, "ADMIN"),
                account(auditor, tenant, "AUDITOR"), account(analyst, tenant, "ANALYST"),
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
