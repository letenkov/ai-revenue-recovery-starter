package recovery;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.*;

import static recovery.InvestigationLoop.*;
import static recovery.Snapshot.*;

final class Investigations {
    record Target(UUID findingId, UUID revisionId) {}
    record Report(UUID findingId, UUID revisionId, boolean stale, Conclusion conclusion) {}
    private final DataSource db;
    private final Identity user;
    private final RecoveryService store;

    Investigations(DataSource db, Identity user) {
        this.db = db;
        this.user = user;
        store = new RecoveryService(db, user);
    }

    void pin(Connection c, UUID job, byte[] payload) throws Exception {
        user.require(Identity.Role.ANALYST);
        var id = FindingReader.uuid(decode(payload));
        var current = new FindingReader(db, user).current(c, id);
        require("CANDIDATE".equals(current.status()), "NOT_CANDIDATE");
        store.execute(c, "insert into investigation_target(tenant,job_id,finding_id,revision_id) values (?,?,?,?)",
                job, id, current.revisionId());
    }

    private Target target(Connection c, UUID job) throws Exception {
        try (var s = store.prepare(c, """
                select finding_id,revision_id from investigation_target where tenant=? and job_id=?
                """, job); var rows = s.executeQuery()) {
            require(rows.next(), "NOT_FOUND");
            return new Target(rows.getObject(1, UUID.class), rows.getObject(2, UUID.class));
        }
    }

    Result run(UUID job, Model model) throws Exception {
        user.require(Identity.Role.ANALYST);
        long start = System.nanoTime();
        var target = store.transaction(c -> target(c, job));
        try {
            var data = InvestigationData.open(db, user, target.findingId(), target.revisionId());
            return new InvestigationLoop(data, System::nanoTime, start).run(model);
        } catch (Csv.Invalid invalid) {
            return new Result(manual(), "SOURCE_UNAVAILABLE", 0, 0, System.nanoTime() - start, List.of());
        }
    }

    private boolean stale(Connection c, Target target, boolean lock) throws Exception {
        if (lock) {
            try (var s = store.prepare(c, "select id from finding where tenant=? and id=? for update",
                    target.findingId()); var rows = s.executeQuery()) {
                require(rows.next(), "NOT_FOUND");
            }
        }
        try {
            var current = new FindingReader(db, user).current(c, target.findingId());
            return !current.revisionId().equals(target.revisionId()) || !"CANDIDATE".equals(current.status());
        } catch (Csv.Invalid missing) {
            if ("NOT_FOUND".equals(missing.code)) return true;
            throw missing;
        }
    }

    void save(Connection c, UUID job, Result result) throws Exception {
        var target = target(c, job);
        boolean stale = stale(c, target, true);
        String outcome = stale ? "STALE" : result.outcome();
        store.execute(c, """
                insert into investigation_result(tenant,job_id,conclusion,outcome,model,prompt_version,prompt_hash,
                    turns,tokens,elapsed_ns) values (?,?,?::jsonb,?,?,?,?,?,?,?)
                """, job, JSON.writeValueAsString(stale ? manual() : result.conclusion()), outcome,
                MODEL, VERSION, HASH, result.turns(), result.tokens(), result.elapsed());
        for (var trace : result.traces())
            store.audit(c, "INVESTIGATION_TOOL", JSON.writeValueAsString(Map.of("revision", target.revisionId(),
                    "trace", trace)), job);
        store.audit(c, "INVESTIGATION_FINISHED", outcome, job);
    }

    Report read(UUID job) throws Exception {
        if (user.role() != Identity.Role.AUDITOR) user.require(Identity.Role.ANALYST);
        return store.transaction(c -> {
            var target = target(c, job);
            try (var s = store.prepare(c, """
                    select conclusion,outcome from investigation_result where tenant=? and job_id=?
                    """, job); var rows = s.executeQuery()) {
                require(rows.next(), "NOT_FOUND");
                boolean stale = "STALE".equals(rows.getString(2)) || stale(c, target, false);
                store.audit(c, "INVESTIGATION_READ", target.revisionId().toString(), job);
                return new Report(target.findingId(), target.revisionId(), stale,
                        stale ? manual() : JSON.readValue(rows.getString(1), Conclusion.class));
            }
        });
    }
}
