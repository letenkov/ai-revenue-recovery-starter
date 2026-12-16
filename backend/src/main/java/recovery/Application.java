package recovery;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import javax.sql.DataSource;
import java.nio.file.Path;

@SpringBootApplication
public class Application {
    static void requireRuntime(DataSource db) throws java.sql.SQLException {
        try (var connection = db.getConnection(); var query = connection.createStatement();
             var rows = query.executeQuery("""
                     select pg_has_role('rr_runtime','USAGE')
                        and not pg_has_role('rr_migrator','MEMBER')
                        and not has_table_privilege('public.audit_event','TRUNCATE')
                     """)) {
            if (!rows.next() || !rows.getBoolean(1)) throw new SecurityException("RUNTIME_ROLE_REQUIRED");
        }
    }

    public static void main(String[] args) {
        try {
            if (args.length == 1 && (args[0].equals("serve-local") || args[0].equals("serve-container"))) {
                String address = args[0].equals("serve-container") ? "0.0.0.0" : "127.0.0.1";
                SpringApplication.run(Application.class, "--spring.main.web-application-type=servlet",
                        "--server.address=" + address, "--server.ssl.enabled=true",
                        "--spring.flyway.enabled=false");
                return;
            }
            if (args.length == 1 && args[0].equals("migrate")) {
                // A separate process receives the schema owner's credentials.
                try (var context = SpringApplication.run(Application.class, "--spring.flyway.enabled=true")) {
                    context.getBean("flyway");
                }
                return;
            }
            var identity = new Identity(System.getenv("RR_TENANT"), System.getenv("RR_ACTOR"),
                    Identity.Role.valueOf(System.getenv("RR_ROLE")));
            if (args.length == 2 && args[0].equals("validate")) {
                identity.require(Identity.Role.ADMIN);
                Snapshot batch = Snapshot.load(Path.of(args[1]), identity.tenant());
                var accounts = batch.accounts().values();
                System.out.println(Snapshot.JSON.writeValueAsString(java.util.Map.of(
                        "snapshot", batch.id(), "manifestSha256", batch.hash(),
                        "contracts", accounts.size(),
                        "events", accounts.stream().mapToInt(a -> a.events.size()).sum(),
                        "invoices", accounts.stream().mapToInt(a -> a.invoices.size()).sum())));
                return;
            }
            boolean exporting = args.length == 3 && args[0].equals("export");
            boolean extracting = args.length == 4 && args[0].equals("extract");
            boolean probing = args.length == 3 && args[0].equals("tools");
            String[] options = exporting || extracting || probing
                    ? new String[]{"--spring.flyway.enabled=false", "--logging.level.root=OFF", "--spring.main.banner-mode=off"}
                    : new String[]{"--spring.flyway.enabled=false"};
            try (var context = SpringApplication.run(Application.class, options)) {
                var db = context.getBean(DataSource.class);
                requireRuntime(db);
                var service = new RecoveryService(db, identity);
                if (probing) {
                    var results = InvestigationProbe.run(db, identity, args[1], args[2]);
                    System.out.println(Snapshot.JSON.writeValueAsString(results));
                } else if (extracting) {
                    System.out.println(Snapshot.JSON.writeValueAsString(service.extract(args[1], args[2], args[3])));
                } else if (exporting) {
                    var report = new Reports(db, identity).export(args[1], args[2]);
                    System.out.println(Snapshot.JSON.writeValueAsString(report));
                } else if (args.length == 2 && args[0].equals("import")) {
                    System.out.println(service.importBatch(Path.of(args[1])));
                } else if (args.length == 4 && args[0].equals("inspect")) {
                    System.out.println(Snapshot.JSON.writeValueAsString(service.inspect(args[1], args[2], args[3])));
                } else if (args.length == 5 && args[0].equals("draft")) {
                    System.out.println(Snapshot.JSON.writeValueAsString(service.draft(args[1], args[2], args[3], args[4])));
                } else if (args.length == 6 && args[0].equals("approve")) {
                    service.approve(args[1], args[2], args[3], args[4], args[5]);
                    System.out.println("APPROVED");
                } else if (args.length == 2 && args[0].equals("run")) {
                    System.out.println(Snapshot.JSON.writeValueAsString(service.reconcile(args[1])));
                } else throw new Csv.Invalid("COMMAND", 0);
            }
        } catch (Csv.Invalid e) {
            System.err.println(e.getMessage());
            System.exit(2);
        } catch (Exception e) {
            System.err.println(e instanceof SecurityException ? "FORBIDDEN" : "STARTUP_OR_JOB_FAILED");
            System.exit(1);
        }
    }
}
