package recovery;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import javax.sql.DataSource;
import java.nio.file.Path;

@SpringBootApplication
public class Application {
    public static void main(String[] args) {
        try {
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
            var app = new SpringApplication(Application.class);
            app.setAddCommandLineProperties(false);
            try (var context = app.run()) {
                var service = new RecoveryService(context.getBean(DataSource.class), identity);
                if (args.length == 2 && args[0].equals("import")) {
                    System.out.println(service.importBatch(Path.of(args[1])));
                } else if (args.length == 4 && args[0].equals("inspect")) {
                    System.out.println(Snapshot.JSON.writeValueAsString(service.inspect(args[1], args[2], args[3])));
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
