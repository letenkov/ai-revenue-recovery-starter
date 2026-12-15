package recovery;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;

import javax.sql.DataSource;
import java.nio.file.*;
import java.sql.*;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static recovery.Identity.Role.*;
import static recovery.Snapshot.*;

@EnabledIfEnvironmentVariable(named = "RR_TEST_DB_URL", matches = "jdbc:postgresql:.+")
class PostgresTest {
    @TempDir Path dir;
    final String tenant = "synthetic-" + UUID.randomUUID();

    private String scalar(DataSource db, String sql) throws SQLException {
        try (var connection = db.getConnection(); var query = connection.prepareStatement(sql)) {
            query.setString(1, tenant);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getString(1);
            }
        }
    }

    private void writeBatch(Snapshot batch, String id) throws Exception {
        ObjectNode manifest = (ObjectNode) JSON.readTree(batch.files().get(MANIFEST));
        manifest.put("tenant", tenant).put("snapshot_id", id);
        Files.createDirectories(dir.resolve("contracts"));
        for (var entry : batch.files().entrySet()) Files.write(dir.resolve(entry.getKey()), entry.getValue());
        Files.write(dir.resolve(MANIFEST), JSON.writeValueAsBytes(manifest));
    }

    @Test void migrateImportApproveReconcileAndSupersede() throws Exception {
        try (var context = SpringApplication.run(Application.class,
                "--spring.datasource.url=" + System.getenv("RR_TEST_DB_URL"))) {
            var db = context.getBean(DataSource.class);
            var admin = new RecoveryService(db,new Identity(tenant,"admin",ADMIN));
            var analyst = new RecoveryService(db,new Identity(tenant,"analyst",ANALYST));
            var controller = new RecoveryService(db,new Identity(tenant,"controller",CONTROLLER));
            var other = new RecoveryService(db,new Identity("foreign-" + tenant,"analyst",ANALYST));
            var batch = Snapshot.load(CoreTest.ROOT,"DEMO");
            writeBatch(batch,"one");
            Files.writeString(dir.resolve("payments.csv"),"tampered");
            assertThrows(Csv.Invalid.class, () -> admin.importBatch(dir));
            assertEquals("0", scalar(db,"select count(*) from snapshot where tenant=?"));
            assertEquals("1", scalar(db,"select count(*) from import_job where tenant=? and status='FAILED'"));

            writeBatch(batch,"one");
            UUID job = admin.importBatch(dir);
            assertEquals(job,admin.importBatch(dir));
            assertEquals("1",scalar(db,"select count(*) from snapshot where tenant=?"));
            assertThrows(Csv.Invalid.class, () -> other.reconcile("one"));
            assertThrows(Csv.Invalid.class, () -> controller.approve("one","C-A","C-A-V1","invented","test"));
            assertEquals("TERM_NOT_APPROVED",analyst.reconcile("one").get("C-A").reason());

            for (String id : batch.accounts().keySet()) {
                String text = decode(batch.files().get("contracts/" + id + ".md"));
                controller.approve("one",id,id+"-V1",text.strip(),"synthetic review");
            }
            CoreTest.golden(analyst.reconcile("one"));
            CoreTest.golden(analyst.reconcile("one"));
            assertEquals("16",scalar(db,"select count(*) from calculation where tenant=?"));
            assertEquals("2",scalar(db,"select count(*) from finding where tenant=?"));
            assertEquals(sha(batch.files().get("contracts/C-A.md")),scalar(db,"""
                    select evidence->'hashes'->>'contracts/C-A.md' from calculation
                    where tenant=? and contract_id='C-A' and outcome='CANDIDATE'
                    """));
            String finding = scalar(db,"select id from finding where tenant=? and contract_id='C-A'");
            try (var c = db.getConnection(); var s = c.prepareStatement("delete from calculation where tenant=?")) {
                s.setString(1,tenant);
                assertThrows(SQLException.class,s::executeUpdate);
            }

            CoreTest.change(batch.files(),"invoices.csv",decode(batch.files().get("invoices.csv"))
                    .replace("I-A,C-A,2026-11,150000.00","I-A,C-A,2026-11,267500.00"));
            writeBatch(batch,"one");
            assertThrows(Csv.Invalid.class, () -> admin.importBatch(dir));
            writeBatch(batch,"two");
            admin.importBatch(dir);
            controller.approve("two","C-A","C-A-V1",decode(batch.files().get("contracts/C-A.md")),"test");
            analyst.reconcile("two");
            analyst.reconcile("one");
            assertEquals(finding,scalar(db,"select id from finding where tenant=? and contract_id='C-A'"));
            assertEquals("CLEAR",scalar(db,"""
                    select c.outcome from finding f join calculation c
                    on c.tenant=f.tenant and c.id=f.current_revision where f.tenant=? and f.contract_id='C-A'
                    """));
        }
    }
}
