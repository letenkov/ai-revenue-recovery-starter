package recovery;

import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

import static recovery.Snapshot.*;

final class Reports {
    private final FindingReader reader;
    private final RecoveryService store;

    Reports(DataSource db, Identity user) {
        reader = new FindingReader(db, user);
        store = reader.store;
    }

    record Dashboard(String period, String potential, String confirmed, String recovered, long blockedCount) {}

    // Publication order is serialized under the tenant/month advisory lock.
    private static final String LATEST = """
            with latest as (
                select distinct on (x.contract_id,x.rule_code)
                    x.tenant,x.id,x.outcome,x.gap,x.reason,x.contract_id
                from calculation x join audit_event e on e.tenant=x.tenant
                    and e.action='CALCULATION' and e.resource=x.id::text
                where x.tenant=? and x.period=?
                order by x.contract_id,x.rule_code,e.id desc
            )
            """;

    record Block(String reason, long count, String example) {}
    record Overview(Dashboard dashboard, FindingReader.FindingList findings, List<Block> blocks) {}

    Overview overview(String period, String query, String status, int offset) throws Exception {
        require(period.matches("[0-9]{4}-(0[1-9]|1[0-2])"), "PERIOD");
        require(query.length() <= 256 && !query.contains("\0") && offset >= 0
                && Set.of("", "CANDIDATE", "CONFIRMED", "REJECTED", "PARTIALLY_RECOVERED", "RECOVERED")
                .contains(status), "QUERY");
        return store.transaction(c -> {
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            var totals = dashboard(c, period);
            var list = reader.page(c, period, query, status, offset);
            var blocks = new ArrayList<Block>();
            try (var s = store.prepare(c, LATEST + """
                    select reason,count(*),min(contract_id) from latest where outcome='BLOCKED'
                    group by reason order by count(*) desc,reason
                    """, period); var rows = s.executeQuery()) {
                while (rows.next()) blocks.add(new Block(rows.getString(1), rows.getLong(2), rows.getString(3)));
            }
            return new Overview(totals, list, blocks);
        });
    }

    Dashboard dashboard(String period) throws Exception {
        require(period != null && period.matches("[0-9]{4}-(0[1-9]|1[0-2])"), "PERIOD");
        return store.transaction(c -> dashboard(c, period));
    }

    private Dashboard dashboard(Connection c, String period) throws SQLException {
        try (var s = store.prepare(c, LATEST + """
                select coalesce(sum(l.gap) filter (where l.outcome='CANDIDATE' and r.decision is null),0),
                       coalesce(sum(r.confirmed_amount) filter (where r.decision='CONFIRM'),0),
                       coalesce(sum(receipts.total),0),
                       count(*) filter (where l.outcome='BLOCKED')
                from latest l
                left join finding f on f.tenant=l.tenant and f.current_revision=l.id
                left join finding_review r on r.tenant=f.tenant and r.finding_id=f.id and r.revision_id=l.id
                left join lateral (
                    select sum(a.amount) as total from recovery_allocation a
                    where a.tenant=f.tenant and a.finding_id=f.id
                ) receipts on true
                """, period); var rows = s.executeQuery()) {
            rows.next();
            var result = new Dashboard(period, money(rows, 1), money(rows, 2), money(rows, 3), rows.getLong(4));
            store.audit(c, "DASHBOARD_READ", period, UUID.randomUUID());
            return result;
        }
    }

    private static String money(ResultSet rows, int column) throws SQLException {
        return rows.getBigDecimal(column).setScale(2).toPlainString();
    }

    record Card(UUID findingId, UUID revisionId, String contractId, String period, String snapshotId,
                String manifestHash, String inputHash, String ruleCode, String ruleVersion, String reason,
                String formula, long accepted, String expected, String invoiced, String potential,
                String currency, List<FindingReader.Fragment> evidence, String limitations) {}

    Card export(String findingId, String revisionId) throws Exception {
        UUID id = FindingReader.uuid(findingId), revision = FindingReader.uuid(revisionId);
        return store.transaction(c -> {
            var card = load(c, id, revision).card();
            store.audit(c, "FINDING_EXPORT", revision.toString(), UUID.randomUUID());
            return card;
        });
    }

    record Pinned(Card card, Evidence evidence) {}

    Pinned load(Connection c, UUID id, UUID revision) throws Exception {
        try (var s = store.prepare(c, """
                select x.contract_id,x.period,x.snapshot_id,b.digest,x.input_hash,x.rule_code,x.rule_version,
                       x.reason,x.accepted,x.expected,x.invoiced,x.gap,x.evidence
                from finding f join calculation x on x.tenant=f.tenant and x.contract_id=f.contract_id
                    and x.period=f.period and x.rule_code=f.rule_code
                join snapshot b on b.tenant=x.tenant and b.id=x.snapshot_id
                where f.tenant=? and f.id=? and x.id=? and x.outcome='CANDIDATE'
                """, id, revision); var rows = s.executeQuery()) {
            require(rows.next(), "NOT_FOUND");
            var evidence = JSON.readValue(rows.getString(13), Evidence.class);
            require(evidence.snapshot().equals(rows.getString(3))
                    && evidence.manifestHash().equals(rows.getString(4)), "SNAPSHOT_HASH");
            require(ReconciliationEngine.VERSION.equals(rows.getString(7))
                    && ReconciliationEngine.RULE.equals(rows.getString(6)), "UNKNOWN_RULE");
            var card = new Card(id, revision, rows.getString(1), rows.getString(2), rows.getString(3),
                    rows.getString(4), rows.getString(5), rows.getString(6), rows.getString(7), rows.getString(8),
                    "expected = HALF_UP(base_fee + max(0, accepted - included_qty) * overage_price, 2); potential = expected - invoiced",
                    rows.getLong(9), money(rows, 10), money(rows, 11), money(rows, 12), "RUB",
                    fragments(c, revision, evidence),
                    "Синтетика. Суммы без НДС. Срез расчёта до решения контролёра и учёта поступлений.");
            return new Pinned(card, evidence);
        }
    }

    // Read each CSV once, preserving the original logical record order and evidence IDs.
    private List<FindingReader.Fragment> fragments(Connection c, UUID revision, Evidence evidence) throws SQLException {
        var wanted = new HashMap<String,Set<Integer>>();
        for (var ref : evidence.rows())
            wanted.computeIfAbsent(ref.file(), ignored -> new HashSet<>()).add(ref.row());
        var excerpts = new HashMap<String,Map<Integer,String>>();
        for (var entry : wanted.entrySet()) {
            String file = entry.getKey();
            try (var s = store.prepare(c, """
                    select content,digest from source_file where tenant=? and snapshot_id=? and name=?
                    """, evidence.snapshot(), file); var rows = s.executeQuery()) {
                require(rows.next(), "SOURCE_MISSING");
                byte[] data = rows.getBytes(1);
                String hash = evidence.hashes().get(file);
                require(sha(data).equals(hash) && hash.equals(rows.getString(2)), "SOURCE_HASH");
                excerpts.put(file, Csv.excerpts(decode(data), HEADERS.get(file).split(",").length, entry.getValue()));
            }
        }
        var result = new ArrayList<FindingReader.Fragment>();
        for (var ref : evidence.rows()) {
            result.add(new FindingReader.Fragment(revision + "." + result.size(), ref.file(),
                    evidence.hashes().get(ref.file()), "row:" + ref.row(), excerpts.get(ref.file()).get(ref.row())));
        }
        for (int i = result.size(); i < evidence.rows().size() + evidence.terms().size(); i++)
            result.add(reader.fragment(c, revision + "." + i, i, evidence));
        return result;
    }
}
