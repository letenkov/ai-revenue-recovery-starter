package recovery;

import org.springframework.scheduling.annotation.Scheduled;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

import static recovery.Identity.Role.*;
import static recovery.JobRequest.Kind;

// One poller per local API process. Other processes may share the same queue.
final class JobWorker {
    record Claim(Identity user, UUID id, Kind kind, int attempt, String digest, byte[] payload) {}
    private final DataSource db;
    private final List<String> tenants;
    private int next;
    private volatile Claim active;

    JobWorker(DataSource db, Collection<String> tenants) {
        this.db = db;
        this.tenants = List.copyOf(tenants);
    }

    @Scheduled(fixedDelay = 250)
    void poll() {
        try {
            for (int i = 0; i < tenants.size(); i++) {
                String tenant = tenants.get(next);
                next = (next + 1) % tenants.size();
                active = claim(tenant);
                if (active != null) {
                    process(active);
                    return;
                }
            }
        } catch (Exception e) {
            // A lost connection leaves a recoverable lease. Do not log request content.
            System.getLogger(JobWorker.class.getName()).log(System.Logger.Level.WARNING,
                    "Job poll failed: " + e.getClass().getSimpleName());
        } finally {
            active = null;
        }
    }

    Claim claim(String tenant) throws Exception {
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            try (var q = c.prepareStatement("""
                    select id,kind,actor,attempts,digest,payload from api_job
                    where tenant=? and ((status='PENDING' and ready_at<=now())
                        or (status='RUNNING' and lease_until<=now()))
                    order by ready_at,id limit 1 for update skip locked
                    """)) {
                q.setString(1, tenant);
                try (var rows = q.executeQuery()) {
                    if (!rows.next()) {
                        c.rollback();
                        return null;
                    }
                    var kind = Kind.valueOf(rows.getString("kind"));
                    var user = new Identity(tenant, rows.getString("actor"), kind == Kind.IMPORT ? ADMIN : ANALYST);
                    UUID id = rows.getObject("id", UUID.class);
                    int attempt = rows.getInt("attempts") + 1;
                    var service = new RecoveryService(db, user);
                    if (attempt > 3) {
                        service.execute(c, """
                                update api_job set status='FAILED',error_code='TIMEOUT',payload=null,
                                    lease_until=null,deadline=null where tenant=? and id=?
                                """, id);
                        service.audit(c, "JOB_FAILED", "TIMEOUT", id);
                        c.commit();
                        return null;
                    }
                    var claim = new Claim(user, id, kind, attempt, rows.getString("digest"), rows.getBytes("payload"));
                    service.execute(c, """
                            update api_job set status='RUNNING',attempts=attempts+1,error_code=null,
                                lease_until=now()+interval '30 seconds',deadline=now()+interval '10 minutes'
                            where tenant=? and id=?
                            """, id);
                    service.audit(c, "JOB_STARTED", kind.name(), id);
                    c.commit();
                    return claim;
                }
            } catch (Exception e) {
                c.rollback();
                throw e;
            }
        }
    }

    @Scheduled(fixedDelay = 10000)
    void heartbeat() throws Exception {
        Claim job = active;
        if (job != null) renew(job);
    }

    int renew(Claim job) throws Exception {
        var service = new RecoveryService(db, job.user());
        return service.transaction(c -> service.execute(c, """
                update api_job set lease_until=least(deadline,clock_timestamp()+interval '30 seconds')
                where tenant=? and id=? and attempts=? and status='RUNNING' and lease_until>clock_timestamp()
                """, job.id(), job.attempt()));
    }

    void process(Claim job) throws Exception {
        var service = new RecoveryService(db, job.user());
        try {
            Snapshot.require(Snapshot.sha(job.payload()).equals(job.digest()), "HASH");
            var investigations = new Investigations(db, job.user());
            var result = job.kind() == Kind.INVESTIGATE
                    ? investigations.run(job.id(), InvestigationLoop::fixture) : null;
            Snapshot batch = job.kind() == Kind.IMPORT ? JobRequest.unpack(job.payload(), job.user().tenant()) : null;
            service.transaction(c -> {
                try (var limits = c.createStatement()) {
                    limits.execute("set local statement_timeout='60s'");
                    limits.execute("set local lock_timeout='10s'");
                }
                if (result != null) {
                    investigations.save(c, job.id(), result);
                } else if (batch != null) {
                    service.persist(c, batch, job.id());
                } else {
                    var run = JobRequest.run(job.payload());
                    service.calculate(c, run.snapshotId(), run.period(), job.id());
                }
                // A stale worker must roll back all writes, including the business audit.
                int changed = service.execute(c, """
                        update api_job set status='SUCCEEDED',payload=null,lease_until=null,deadline=null
                        where tenant=? and id=? and attempts=? and status='RUNNING' and lease_until>clock_timestamp()
                        """, job.id(), job.attempt());
                if (changed != 1) throw new LostLease();
                service.audit(c, "JOB_SUCCEEDED", job.kind().name(), job.id());
                return null;
            });
        } catch (LostLease expired) {
            // The next poll reclaims the expired attempt.
        } catch (Exception failure) {
            boolean retry = !(failure instanceof Csv.Invalid) && job.attempt() < 3;
            String code = failure instanceof Csv.Invalid invalid ? invalid.code : "PROCESSING_FAILED";
            service.transaction(c -> {
                int changed = service.execute(c, """
                        with scope as (select ?::text as owner)
                        update api_job set status=?,error_code=?,lease_until=null,deadline=null,
                            ready_at=now()+? * interval '1 second',payload=case when ? then payload else null end
                        from scope where tenant=scope.owner and id=? and status='RUNNING'
                            and attempts=? and lease_until>clock_timestamp()
                        """, retry ? "PENDING" : "FAILED", code, 1 << job.attempt(), retry, job.id(), job.attempt());
                if (changed == 1) service.audit(c, retry ? "JOB_RETRY" : "JOB_FAILED", code, job.id());
                return null;
            });
        }
    }

    private static final class LostLease extends Exception {}
}
