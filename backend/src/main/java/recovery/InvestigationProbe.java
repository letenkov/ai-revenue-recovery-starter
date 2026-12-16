package recovery;

import javax.sql.DataSource;
import java.util.*;

import static recovery.InvestigationTools.Tool;
import static recovery.InvestigationTools.Reply;
import static recovery.Snapshot.*;

/** Trusted CLI adapter. Read the pinned case first, then audit only hashes and technical metadata. */
final class InvestigationProbe {
    static Map<Tool,Reply> run(DataSource db, Identity user, String finding, String revision) throws Exception {
        var id = FindingReader.uuid(finding);
        var rev = FindingReader.uuid(revision);
        var data = InvestigationData.open(db, user, id, rev);
        var tools = new InvestigationTools(data, System::nanoTime);
        var results = new EnumMap<Tool,Reply>(Tool.class);
        for (var tool : Tool.values()) {
            var args = switch (tool) {
                case getFinding, getCalculation -> Map.of("findingId", finding);
                case getEvidence -> Map.of("evidenceId", data.termEvidence);
                default -> Map.of("contractId", data.card.contractId(), "period", data.card.period());
            };
            results.put(tool, tools.call(tool.name(), JSON.writeValueAsBytes(args)));
        }
        var store = new RecoveryService(db, user);
        return store.transaction(c -> {
            var current = new FindingReader(db, user).current(c, id);
            require(current.revisionId().equals(rev) && current.status().equals("CANDIDATE"), "STALE_REVISION");
            var run = UUID.randomUUID();
            for (var trace : tools.traces())
                store.audit(c, "INVESTIGATION_TOOL", JSON.writeValueAsString(Map.of("revision", rev, "trace", trace)), run);
            return results;
        });
    }
}
