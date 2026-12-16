package recovery;

import javax.sql.DataSource;
import recovery.Evidence.Span;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;

import static recovery.Identity.Role.*;
import static recovery.ReconciliationEngine.*;
import static recovery.Snapshot.*;

final class RecoveryService {
    private final DataSource db;
    private final Identity user;

    RecoveryService(DataSource db, Identity user) {
        this.db = db;
        this.user = user;
    }

    interface Work<T> { T run(Connection connection) throws Exception; }
    <T> T transaction(Work<T> work) throws Exception {
        try (Connection c = db.getConnection()) {
            c.setAutoCommit(false);
            try {
                T value = work.run(c);
                c.commit();
                return value;
            } catch (Exception e) {
                c.rollback();
                throw e;
            }
        }
    }

    // Every statement is scoped by the authenticated tenant in position 1.
    PreparedStatement prepare(Connection c, String sql, Object... args) throws SQLException {
        var statement = c.prepareStatement(sql);
        statement.setString(1, user.tenant());
        for (int i = 0; i < args.length; i++) statement.setObject(i + 2, args[i]);
        return statement;
    }

    int execute(Connection c, String sql, Object... args) throws SQLException {
        try (var s = prepare(c, sql, args)) { return s.executeUpdate(); }
    }

    void audit(Connection c, String action, String resource, UUID correlation) throws SQLException {
        execute(c, "insert into audit_event(tenant,actor,action,resource,correlation_id) values (?,?,?,?,?)",
                user.actor(), action, resource, correlation);
    }

    record Job(UUID id, String status, UUID correlationId) {}

    Job submit(JobRequest.Kind kind, String key, byte[] payload) throws Exception {
        user.require(kind == JobRequest.Kind.IMPORT ? ADMIN : ANALYST);
        require(key != null && !key.isBlank() && key.length() <= 256, "IDEMPOTENCY_KEY");
        require(payload.length > 0 && payload.length <= LIMIT, "REQUEST_SIZE");
        String keyHash = sha(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String digest = sha(payload);
        return transaction(c -> {
            UUID id = UUID.randomUUID();
            int inserted = execute(c, """
                    insert into api_job(tenant,id,kind,actor,key_hash,digest,payload)
                    values (?,?,?,?,?,?,?) on conflict (tenant,kind,key_hash) do nothing
                    """, id, kind.name(), user.actor(), keyHash, digest, payload);
            if (inserted == 0) {
                try (var s = prepare(c, """
                        select id,status,digest from api_job where tenant=? and kind=? and key_hash=?
                        """, kind.name(), keyHash); var rows = s.executeQuery()) {
                    require(rows.next() && digest.equals(rows.getString("digest")), "IDEMPOTENCY_CONFLICT");
                    UUID existing = rows.getObject("id", UUID.class);
                    return new Job(existing, rows.getString("status"), existing);
                }
            }
            if (kind == JobRequest.Kind.INVESTIGATE)
                new Investigations(db, user).pin(c, id, payload);
            if (kind == JobRequest.Kind.RUN) {
                var run = JobRequest.run(payload);
                try (var s = prepare(c, "select period from snapshot where tenant=? and id=?", run.snapshotId());
                     var rows = s.executeQuery()) {
                    require(rows.next(), "NOT_FOUND");
                    require(run.period().equals(rows.getString(1)), "PERIOD_MISMATCH");
                }
            }
            audit(c, "JOB_SUBMITTED", kind.name(), id);
            return new Job(id, "PENDING", id);
        });
    }

    Optional<Job> job(UUID id) throws Exception {
        return transaction(c -> {
            // HTTP imports and their immutable M1 import record can share an ID.
            try (var query = prepare(c, """
                    with scope as (select ?::text as owner, ?::uuid as job_id)
                    select status,kind from api_job,scope where tenant=owner and id=job_id
                    union all
                    select status,'IMPORT' from import_job,scope where tenant=owner and id=job_id
                    """, id); var rows = query.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                if (user.role() != AUDITOR) user.require("IMPORT".equals(rows.getString("kind")) ? ADMIN : ANALYST);
                String status = rows.getString("status");
                audit(c, "JOB_READ", id.toString(), id);
                return Optional.of(new Job(id, status, id));
            }
        });
    }

    UUID importBatch(Path dir) throws Exception {
        user.require(ADMIN);
        UUID job = UUID.randomUUID();
        try {
            Snapshot batch = Snapshot.load(dir, user.tenant());
            return transaction(c -> persist(c, batch, job));
        } catch (Exception e) {
            Csv.Invalid issue = e instanceof Csv.Invalid invalid ? invalid : new Csv.Invalid("IMPORT_FAILED", 0);
            transaction(c -> {
                execute(c, """
                        insert into import_job(tenant,id,actor,status,error_code,record_number)
                        values (?,?,?,'FAILED',?,?)
                        """, job, user.actor(), issue.code, issue.row);
                audit(c, "IMPORT_FAILED", issue.code, job);
                return null;
            });
            throw issue;
        }
    }

    UUID persist(Connection c, Snapshot batch, UUID job) throws SQLException {
        user.require(ADMIN);
        int inserted = execute(c, "insert into snapshot values (?,?,?,?,?) on conflict do nothing",
                batch.id(), batch.period().toString(), batch.hash(), job);
        if (inserted == 0) {
            try (var s = prepare(c, "select job from snapshot where tenant=? and id=? and digest=?",
                    batch.id(), batch.hash()); var rows = s.executeQuery()) {
                require(rows.next(), "SNAPSHOT_CONFLICT");
                return rows.getObject(1, UUID.class);
            }
        }
        execute(c, "insert into import_job(tenant,id,actor,status) values (?,?,?,'SUCCEEDED')", job, user.actor());
        for (var entry : batch.files().entrySet()) {
            execute(c, "insert into source_file values (?,?,?,?,?)",
                    batch.id(), entry.getKey(), sha(entry.getValue()), entry.getValue());
        }
        for (var entry : batch.documents().entrySet()) {
            var segments = c.createArrayOf("text", entry.getValue().segments().toArray());
            execute(c, "insert into document_text values (?,?,?,?)", batch.id(), entry.getKey(), segments);
        }
        audit(c, "IMPORT", batch.id(), job);
        return job;
    }

    private Snapshot loadBatch(Connection c, String id) throws SQLException {
        String digest;
        try (var s = prepare(c, "select digest from snapshot where tenant=? and id=? for update", id);
             var rows = s.executeQuery()) {
            require(rows.next(), "NOT_FOUND");
            digest = rows.getString(1);
        }
        var files = new TreeMap<String,byte[]>();
        try (var s = prepare(c, "select name,content,digest from source_file where tenant=? and snapshot_id=?", id);
             var rows = s.executeQuery()) {
            while (rows.next()) {
                byte[] content = rows.getBytes(2);
                require(sha(content).equals(rows.getString(3)), "SOURCE_HASH");
                files.put(rows.getString(1), content);
            }
        }
        var stored = new HashMap<String,ContractText>();
        try (var s = prepare(c, "select document,segments from document_text where tenant=? and snapshot_id=?", id);
             var rows = s.executeQuery()) {
            while (rows.next()) {
                var parts = (String[]) rows.getArray(2).getArray();
                stored.put(rows.getString(1), new ContractText(Arrays.asList(parts)));
            }
        }
        Snapshot batch = Snapshot.parse(files, user.tenant(), stored);
        require(batch.id().equals(id) && batch.hash().equals(digest), "SNAPSHOT_HASH");
        return batch;
    }

    void approve(String snapshot, String contract, String version, String quote, String reason) throws Exception {
        user.require(CONTROLLER);
        require(!quote.isBlank() && !reason.isBlank(), "APPROVAL_REQUIRED");
        transaction(c -> {
            Snapshot batch = loadBatch(c, snapshot);
            Span span = Evidence.verify(batch, contract, version, quote, user.actor());
            saveApproval(c, snapshot, contract, version, span, reason, UUID.randomUUID());
            return null;
        });
    }

    private void saveApproval(Connection c, String snapshot, String contract, String version,
                              Span span, String reason, UUID correlation) throws SQLException {
        int inserted = execute(c, """
                insert into term_approval(tenant,snapshot_id,contract_id,version_id,document,start_offset,quote,actor,reason)
                values (?,?,?,?,?,?,?,?,?) on conflict do nothing
                """, snapshot, contract, version, span.file(), span.offset(), span.quote(), user.actor(), reason);
        require(inserted == 1, "ALREADY_APPROVED");
        audit(c, "TERM_APPROVED", snapshot, correlation);
    }

    record Draft(UUID termId, int expectedVersion, Span source) {}

    Draft draft(String snapshot, String contract, String version, String quote) throws Exception {
        user.require(CONTROLLER);
        return transaction(c -> {
            var batch = loadBatch(c, snapshot);
            var span = Evidence.verify(batch, contract, version, quote, user.actor());
            return saveDraft(c, snapshot, contract, version, span);
        });
    }

    private Draft saveDraft(Connection c, String snapshot, String contract, String version, Span span)
            throws SQLException {
        UUID id = UUID.randomUUID();
        execute(c, """
                insert into term_draft(tenant,id,snapshot_id,contract_id,version_id,document,start_offset,quote,actor)
                values (?,?,?,?,?,?,?,?,?)
                """, id, snapshot, contract, version, span.file(), span.offset(), span.quote(), user.actor());
        audit(c, "TERM_DRAFT", snapshot, id);
        return new Draft(id, 0, span);
    }

    TermExtraction.Result extract(String snapshot, String contract, String version) throws Exception {
        user.require(CONTROLLER);
        return transaction(c -> {
            var batch = loadBatch(c, snapshot);
            var term = findTerm(batch, contract, version);
            var proposal = TermExtraction.checked(batch, contract, term, TermExtraction::mock);
            Draft draft = null;
            if (!proposal.get("needs_review").booleanValue()) {
                for (var ref : proposal.get("evidence")) {
                    var span = Evidence.verify(batch, contract, version, ref.get("quote").asText(), user.actor());
                    require(span.file().equals(ref.get("source_ref").asText()), "SPAN_MISMATCH");
                    if (ref.get("field").asText().equals("base_fee"))
                        draft = saveDraft(c, snapshot, contract, version, span);
                }
            }
            audit(c, draft == null ? "TERM_EXTRACTION_ABSTAINED" : "TERM_EXTRACTED",
                    snapshot + "/" + contract + "/" + version, draft == null ? UUID.randomUUID() : draft.termId());
            return new TermExtraction.Result(TermExtraction.MODEL, snapshot, contract, version,
                    sha(batch.files().get(term.document())), proposal, draft);
        });
    }

    record ApprovalStatus(UUID termId, String snapshotId, String period, String contractId, String versionId,
                          String document, String quote, String status) {}

    ApprovalStatus approvalStatus(UUID id) throws Exception {
        user.require(CONTROLLER);
        return transaction(c -> {
            // Different drafts may refer to the same approved contract version.
            try (var s = prepare(c, """
                    select d.snapshot_id, s.period, d.contract_id, d.version_id, d.document, d.quote,
                           case when a.tenant is null then 'PENDING' else 'APPROVED' end
                    from term_draft d
                    join snapshot s on s.tenant=d.tenant and s.id=d.snapshot_id
                    left join term_approval a on a.tenant=d.tenant and a.snapshot_id=d.snapshot_id
                        and a.contract_id=d.contract_id and a.version_id=d.version_id
                    where d.tenant=? and d.id=? and d.actor=?
                    """, id, user.actor()); var rows = s.executeQuery()) {
                require(rows.next(), "NOT_FOUND");
                var status = new ApprovalStatus(id, rows.getString(1), rows.getString(2), rows.getString(3),
                        rows.getString(4), rows.getString(5), rows.getString(6), rows.getString(7));
                audit(c, "TERM_STATUS_READ", id.toString(), UUID.randomUUID());
                return status;
            }
        });
    }

    void approveDraft(UUID id, long expectedVersion, String reason) throws Exception {
        user.require(CONTROLLER);
        require(!reason.isBlank() && !reason.contains("\0"), "APPROVAL_REQUIRED");
        transaction(c -> {
            try (var s = prepare(c, """
                    select snapshot_id,contract_id,version_id,document,start_offset,quote
                    from term_draft where tenant=? and id=? and actor=?
                    """, id, user.actor()); var rows = s.executeQuery()) {
                require(rows.next(), "NOT_FOUND");
                require(expectedVersion == 0, "STALE_VERSION");
                String snapshot = rows.getString(1), contract = rows.getString(2), version = rows.getString(3);
                var span = Evidence.verify(loadBatch(c, snapshot), contract, version, rows.getString(6), user.actor());
                require(span.file().equals(rows.getString(4)) && span.offset() == rows.getInt(5), "SPAN_MISMATCH");
                saveApproval(c, snapshot, contract, version, span, reason, id);
            }
            return null;
        });
    }

    private static Term findTerm(Snapshot batch, String contract, String version) {
        Account a = batch.accounts().get(contract);
        require(a != null, "NOT_FOUND");
        return a.terms.stream().filter(t -> t.version().equals(version)).findFirst()
                .orElseThrow(() -> new Csv.Invalid("NOT_FOUND", 0));
    }

    record Document(String hash, String text, List<String> segments, String version, String from, String until, String base, long included, String price) {}

    Document inspect(String snapshot, String contract, String version) throws Exception {
        user.require(CONTROLLER);
        return transaction(c -> {
            Snapshot batch = loadBatch(c, snapshot);
            var term = findTerm(batch, contract, version);
            byte[] data = batch.files().get(term.document());
            audit(c, "INSPECT", snapshot, UUID.randomUUID());
            var source = batch.documents().get(term.document());
            return new Document(sha(data), batch.text(term.document()), source == null ? List.of() : source.segments(),
                    term.version(), term.from().toString(),
                    term.until().toString(), term.base().toPlainString(), term.included(), term.price().toPlainString());
        });
    }

    Map<String,Result> reconcile(String snapshot) throws Exception {
        user.require(ANALYST);
        return transaction(c -> calculate(c, snapshot, null, UUID.randomUUID()));
    }

    Map<String,Result> calculate(Connection c, String snapshot, String period, UUID run) throws Exception {
        user.require(ANALYST);
        Snapshot batch = loadBatch(c, snapshot);
        require(period == null || period.equals(batch.period().toString()), "PERIOD_MISMATCH");
        // Serialize publication of overlapping snapshots for this tenant and month.
        try (var lock = prepare(c, "select pg_advisory_xact_lock(hashtext(?),hashtext(?))",
                batch.period().toString())) {
            lock.execute();
        }
        var approvals = new HashMap<String,Map<String,Span>>();
        try (var s = prepare(c, """
                select contract_id,version_id,document,start_offset,quote,actor
                from term_approval where tenant=? and snapshot_id=?
                """, snapshot); var rows = s.executeQuery()) {
            while (rows.next()) {
                String file = rows.getString(3);
                var source = batch.documents().get(file);
                String locator = source == null ? null : source.locator(file, rows.getInt(4), rows.getString(5).length());
                approvals.computeIfAbsent(rows.getString(1), k -> new TreeMap<>())
                        .put(rows.getString(2), new Span(file, rows.getInt(4),
                                rows.getString(5), rows.getString(6), locator));
            }
        }
        var hashes = new TreeMap<String,String>();
        batch.files().forEach((name, data) -> hashes.put(name, sha(data)));
        var results = new TreeMap<String,Result>();
        for (var entry : batch.accounts().entrySet()) {
            String contract = entry.getKey();
            Account account = entry.getValue();
            Map<String,Span> spans = approvals.getOrDefault(contract, Map.of());
            Evidence evidence = Evidence.collect(batch, contract, spans, hashes);
            Result result = evaluate(account.input(batch.period(), evidence.terms().keySet()));
            recordResult(c, batch, contract, result, JSON.writeValueAsString(evidence),
                    evidence.inputHash(contract), run);
            results.put(contract, result);
        }
        audit(c, "RECONCILE", snapshot, run);
        return results;
    }

    private void recordResult(Connection c, Snapshot batch, String contract, Result r,
                              String evidence, String hash, UUID run) throws SQLException {
        String month = batch.period().toString();
        UUID revision = UUID.randomUUID();
        int inserted = execute(c, """
                insert into calculation(tenant,id,snapshot_id,contract_id,period,rule_code,rule_version,
                  input_hash,outcome,reason,accepted,expected,invoiced,gap,evidence)
                values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb)
                on conflict (tenant,contract_id,period,rule_code,input_hash) do nothing
                """, revision, batch.id(), contract, month, RULE, VERSION, hash, r.outcome().name(), r.reason(),
                r.accepted(), r.expected(), r.invoiced(), r.gap(), evidence);
        if (inserted == 0) return; // replay never reactivates an older revision
        if (r.outcome() == Outcome.CANDIDATE) {
            execute(c, """
                    insert into finding(tenant,id,contract_id,period,rule_code,current_revision)
                    values (?,?,?,?,?,?) on conflict (tenant,contract_id,period,rule_code)
                    do update set current_revision=excluded.current_revision,row_version=finding.row_version+1
                    """, UUID.randomUUID(), contract, month, RULE, revision);
        } else {
            execute(c, """
                    with scope as (select ?::text as owner)
                    update finding set current_revision=?,row_version=row_version+1
                    from scope where tenant=scope.owner and contract_id=? and period=? and rule_code=?
                    """, revision, contract, month, RULE);
        }
        audit(c, "CALCULATION", revision.toString(), run);
    }
}
