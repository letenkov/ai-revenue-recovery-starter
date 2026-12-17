package recovery;

import javax.sql.DataSource;
import java.sql.*;
import java.util.*;
import java.util.stream.IntStream;

import static recovery.Identity.Role.*;
import static recovery.Snapshot.*;

final class FindingReader {
    final RecoveryService store;

    FindingReader(DataSource db, Identity user) {
        if (!Set.of(ANALYST, CONTROLLER, AUDITOR).contains(user.role()))
            throw new SecurityException("FORBIDDEN");
        store = new RecoveryService(db, user);
    }

    record Finding(UUID id, UUID revisionId, String contractId, String period, String potential,
                   String currency, String status, long rowVersion, List<String> evidenceIds) {}
    record FindingList(List<Finding> items, boolean truncated) {}
    record Fragment(String id, String sourceId, String sourceHash, String locator, String excerpt) {}

    // Select the pointer and the revision in the same statement, without sending quotes to the list.
    private static final String SOURCES = """
            jsonb_array_length(c.evidence->'rows') +
            (select count(*) from jsonb_object_keys(c.evidence->'terms')) as sources,
            """;
    private static final String CURRENT = """
            select f.id, f.current_revision, f.contract_id, f.period, c.gap, f.row_version,
            """ + SOURCES + """
                   case when r.decision='REJECT' then 'REJECTED'
                        when r.decision is null then 'CANDIDATE'
                        when ledger.total=r.confirmed_amount then 'RECOVERED'
                        when ledger.total>0 then 'PARTIALLY_RECOVERED'
                        else 'CONFIRMED' end as status
            from finding f join calculation c on c.tenant=f.tenant and c.id=f.current_revision
            left join finding_review r on r.tenant=f.tenant and r.finding_id=f.id and r.revision_id=c.id
            left join lateral (
                select sum(a.amount) as total from recovery_allocation a
                where a.tenant=f.tenant and a.finding_id=f.id
            ) ledger on true
            where f.tenant=? and c.outcome='CANDIDATE'
            """;

    // A replay must return the original result, even after later payments or revisions.
    Optional<Finding> replay(Connection c, String keyHash, String digest) throws SQLException {
        try (var s = store.prepare(c, """
                select a.finding_id, a.revision_id, c.contract_id, c.period, c.gap, a.result_version,
                """ + SOURCES + """
                       a.result_status, a.request_hash
                from recovery_allocation a join calculation c on c.tenant=a.tenant and c.id=a.revision_id
                where a.tenant=? and a.key_hash=?
                """, keyHash); var rows = s.executeQuery()) {
            if (!rows.next()) return Optional.empty();
            require(digest.equals(rows.getString(9)), "IDEMPOTENCY_CONFLICT");
            return Optional.of(finding(rows));
        }
    }

    private static Finding finding(ResultSet row) throws SQLException {
        UUID revision = row.getObject(2, UUID.class);
        var ids = IntStream.range(0, row.getInt(7)).mapToObj(i -> revision + "." + i).toList();
        return new Finding(row.getObject(1, UUID.class), revision, row.getString(3), row.getString(4),
                row.getBigDecimal(5).toPlainString(), "RUB", row.getString(8), row.getLong(6), ids);
    }

    FindingList list(String period) throws Exception {
        require(period != null && period.matches("[0-9]{4}-(0[1-9]|1[0-2])"), "PERIOD");
        return store.transaction(c -> page(c, period, "", "", 0));
    }

    FindingList page(Connection c, String period, String query, String status, int offset) throws SQLException {
        var items = new ArrayList<Finding>();
        String sql = "select * from (" + CURRENT + """
                and f.period=?) items
                where strpos(lower(contract_id), lower(?)) > 0 and (?='' or status=?)
                order by gap desc, id limit 101 offset ?
                """;
        try (var s = store.prepare(c, sql, period, query, status, status, offset); var rows = s.executeQuery()) {
            while (items.size() < 100 && rows.next()) items.add(finding(rows));
            boolean truncated = items.size() == 100 && rows.next();
            store.audit(c, "FINDING_LIST", period, UUID.randomUUID());
            return new FindingList(items, truncated);
        }
    }

    record Breakdown(UUID revisionId, String expected, String invoiced, List<String> sources) {}

    Breakdown breakdown(String findingId, String revisionId) throws Exception {
        UUID id = uuid(findingId), revision = uuid(revisionId);
        return store.transaction(c -> {
            try (var s = store.prepare(c, """
                    select x.expected,x.invoiced,x.evidence from finding f
                    join calculation x on x.tenant=f.tenant and x.id=f.current_revision
                    where f.tenant=? and f.id=? and x.id=? and x.outcome='CANDIDATE'
                    """, id, revision); var rows = s.executeQuery()) {
                require(rows.next(), "NOT_FOUND");
                var evidence = JSON.readValue(rows.getString(3), Evidence.class);
                // Same index as fragment(). Raw document text still requires a verified evidence read.
                var sources = new ArrayList<String>();
                evidence.rows().forEach(row -> sources.add(row.file() + " · " + row.row()));
                new TreeMap<>(evidence.terms()).values().forEach(span -> sources.add(span.file()));
                store.audit(c, "BREAKDOWN_READ", revision.toString(), UUID.randomUUID());
                return new Breakdown(revision, rows.getBigDecimal(1).toPlainString(),
                        rows.getBigDecimal(2).toPlainString(), sources);
            }
        });
    }

    static UUID uuid(String value) {
        try {
            var id = UUID.fromString(value);
            require(id.toString().equals(value), "NOT_FOUND");
            return id;
        } catch (IllegalArgumentException ex) {
            throw new Csv.Invalid("NOT_FOUND", 0);
        }
    }

    Finding get(String id) throws Exception {
        UUID key = uuid(id);
        return store.transaction(c -> {
            Finding result = current(c, key);
            store.audit(c, "FINDING_READ", result.revisionId().toString(), UUID.randomUUID());
            return result;
        });
    }

    Finding current(Connection c, UUID key) throws SQLException {
        try (var s = store.prepare(c, CURRENT + " and f.id=?", key); var rows = s.executeQuery()) {
            require(rows.next(), "NOT_FOUND");
            return finding(rows);
        }
    }

    Fragment evidence(String id) throws Exception {
        require(id.matches("[0-9a-f-]{36}\\.(0|[1-9][0-9]{0,8})"), "NOT_FOUND");
        UUID revision = uuid(id.substring(0, 36));
        int index = Integer.parseInt(id.substring(37));
        return store.transaction(c -> {
            // Historical candidate evidence remains addressable after the current pointer moves.
            try (var s = store.prepare(c, """
                    select c.evidence, c.snapshot_id, s.digest
                    from calculation c join snapshot s on s.tenant=c.tenant and s.id=c.snapshot_id
                    where c.tenant=? and c.id=? and c.outcome='CANDIDATE'
                    """, revision); var rows = s.executeQuery()) {
                require(rows.next(), "NOT_FOUND");
                var evidence = JSON.readValue(rows.getString(1), Evidence.class);
                require(evidence.snapshot().equals(rows.getString(2))
                        && evidence.manifestHash().equals(rows.getString(3)), "SNAPSHOT_HASH");
                Fragment fragment = fragment(c, id, index, evidence);
                store.audit(c, "EVIDENCE_READ", id, UUID.randomUUID());
                return fragment;
            }
        });
    }

    Fragment fragment(Connection c, String id, int index, Evidence evidence) throws SQLException {
        // Stable ordering for existing JSONB revisions: logical CSV records, then terms by version.
        int count = evidence.rows().size();
        require(index < count + evidence.terms().size(), "NOT_FOUND");
        var ref = index < count ? evidence.rows().get(index) : null;
        var span = ref == null ? new TreeMap<>(evidence.terms()).values().stream()
                .skip(index - count).findFirst().orElseThrow() : null;
        String file = ref != null ? ref.file() : span.file();
        String hash = evidence.hashes().get(file);
        try (var s = store.prepare(c, """
                select f.digest, f.content, d.segments from source_file f
                left join document_text d on d.tenant=f.tenant and d.snapshot_id=f.snapshot_id and d.document=f.name
                where f.tenant=? and f.snapshot_id=? and f.name=?
                """, evidence.snapshot(), file); var rows = s.executeQuery()) {
            require(rows.next(), "SOURCE_MISSING");
            byte[] data = rows.getBytes(2);
            require(sha(data).equals(hash) && hash.equals(rows.getString(1)), "SOURCE_HASH");
            if (ref != null) {
                int columns = HEADERS.get(file).split(",").length;
                return new Fragment(id, file, hash, "row:" + ref.row(), Csv.excerpt(decode(data), columns, ref.row()));
            }
            String text;
            String locator = "offset:" + span.offset();
            if (file.endsWith(".md")) {
                text = decode(data);
            } else {
                var parts = rows.getArray(3);
                require(parts != null, "MISSING_DOCUMENT_TEXT");
                var source = new ContractText(Arrays.asList((String[]) parts.getArray()));
                text = source.text();
                String segment = source.locator(file, span.offset(), span.quote().length());
                require(segment.equals(span.locator()), "SPAN_MISMATCH");
                locator = segment + ":" + locator;
            }
            require(text.startsWith(span.quote(), span.offset()), "SPAN_MISMATCH");
            return new Fragment(id, file, hash, locator, span.quote());
        }
    }
}
