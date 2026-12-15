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
                account(other, "OTHER", "ADMIN")) + "]";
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
