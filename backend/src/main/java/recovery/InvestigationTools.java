package recovery;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.function.LongSupplier;

import static recovery.Snapshot.*;

/** A single run bound by the caller, with no tool for changing context or performing I/O. */
final class InvestigationTools {
    enum Tool {
        getFinding, getContractTerms, getCoverage, listServiceEvents,
        listInvoices, listPayments, getEvidence, getCalculation
    }
    enum Error { DENIED, INVALID_ARGUMENTS, INVALID_CURSOR, CALL_LIMIT, TIME_LIMIT, RESULT_LIMIT }
    record Reply(JsonNode data, Error error) {}
    record Trace(String tool, String argumentsHash, String resultHash, long elapsedNanos, String outcome) {}
    private record Cursor(Tool tool, int offset) {}
    private static final long TOTAL = Duration.ofSeconds(60).toNanos();
    private static final long PER_CALL = Duration.ofSeconds(5).toNanos();
    private final InvestigationData data;
    private final LongSupplier clock;
    private final long started;
    private final Map<String,Cursor> cursors = new HashMap<>();
    private final List<Trace> traces = new ArrayList<>();
    private boolean expired;

    InvestigationTools(InvestigationData data, LongSupplier clock) {
        this.data = data;
        this.clock = clock;
        started = clock.getAsLong();
    }

    synchronized List<Trace> traces() { return List.copyOf(traces); }

    synchronized Reply call(String name, byte[] arguments) {
        if (expired) return new Reply(null, Error.TIME_LIMIT);
        if (traces.size() >= 8) return new Reply(null, Error.CALL_LIMIT);
        long start = clock.getAsLong();
        Tool tool = null;
        Reply reply;
        boolean bounded = arguments != null && arguments.length <= 4096;
        try {
            if (start - started >= TOTAL) reply = new Reply(null, Error.TIME_LIMIT);
            else if (name == null || name.length() > 32) reply = new Reply(null, Error.DENIED);
            else {
                try { tool = Tool.valueOf(name); }
                catch (IllegalArgumentException unknown) { /* closed catalogue */ }
                if (tool == null) reply = new Reply(null, Error.DENIED);
                else if (!bounded) reply = new Reply(null, Error.INVALID_ARGUMENTS);
                else reply = dispatch(tool, JSON.readTree(decode(arguments)));
            }
        } catch (IOException | IllegalArgumentException badInput) {
            reply = new Reply(null, Error.INVALID_ARGUMENTS);
        }
        byte[] bytes = encode(reply);
        if (bytes.length > 65536) {
            reply = new Reply(null, Error.RESULT_LIMIT);
            bytes = encode(reply);
        }
        long end = clock.getAsLong();
        if (reply.error() == Error.TIME_LIMIT || end - start >= PER_CALL || end - started >= TOTAL) {
            expired = true;
            reply = new Reply(null, Error.TIME_LIMIT);
            bytes = encode(reply);
        }
        traces.add(new Trace(tool == null ? "unknown" : tool.name(), bounded ? sha(arguments) : null,
                sha(bytes), end - start, reply.error() == null ? "OK" : reply.error().name()));
        return reply;
    }

    private static byte[] encode(Object value) {
        try { return JSON.writeValueAsBytes(value); }
        catch (IOException e) { throw new Csv.Invalid("TOOL_ENCODING", 0); }
    }

    private Reply dispatch(Tool tool, JsonNode args) {
        if (args == null || !args.isObject()) return new Reply(null, Error.INVALID_ARGUMENTS);
        var c = data.card;
        if (tool == Tool.getFinding || tool == Tool.getCalculation) {
            if (args.size() != 1 || !c.findingId().toString().equals(args.path("findingId").textValue()))
                return new Reply(null, Error.DENIED);
            if (tool == Tool.getFinding)
                return ok(Map.of("findingId", c.findingId(), "revisionId", c.revisionId(), "snapshotId", c.snapshotId(),
                        "contractId", c.contractId(), "period", c.period(), "currency", c.currency(),
                        "status", "CANDIDATE", "potential", c.potential(), "reason", c.reason()));
            return ok(Map.of("ruleCode", c.ruleCode(), "ruleVersion", c.ruleVersion(), "inputHash", c.inputHash(),
                    "formula", c.formula(), "accepted", c.accepted(), "expected", c.expected(), "invoiced", c.invoiced(),
                    "potential", c.potential(), "currency", c.currency(), "term", data.tariff));
        }
        if (tool == Tool.getEvidence) {
            var fragment = data.evidence.get(args.path("evidenceId").textValue());
            if (args.size() != 1 || fragment == null) return new Reply(null, Error.DENIED);
            return ok(excerpt(fragment));
        }
        // Never derive tenant, revision or scope from tool input.
        boolean list = tool == Tool.listServiceEvents || tool == Tool.listInvoices || tool == Tool.listPayments;
        if (!c.contractId().equals(args.path("contractId").textValue())
                || !c.period().equals(args.path("period").textValue())
                || args.size() != (list && args.has("cursor") ? 3 : 2))
            return new Reply(null, Error.DENIED);
        return switch (tool) {
            case getContractTerms -> ok(Map.of("approved", true, "term", data.tariff,
                    "span", excerpt(data.evidence.get(data.termEvidence))));
            case getCoverage -> ok(data.coverage);
            case listServiceEvents -> page(tool, args, data.events);
            case listInvoices -> page(tool, args, data.invoices);
            case listPayments -> page(tool, args, data.payments);
            default -> new Reply(null, Error.DENIED);
        };
    }

    private Reply page(Tool tool, JsonNode args, List<Map<String,String>> rows) {
        int offset = 0;
        if (args.hasNonNull("cursor")) {
            var cursor = cursors.get(args.get("cursor").textValue());
            if (cursor == null || cursor.tool() != tool) return new Reply(null, Error.INVALID_CURSOR);
            offset = cursor.offset();
        }
        int end = Math.min(rows.size(), offset + 100);
        var result = JSON.createObjectNode().put("totalRows", rows.size());
        result.set("items", JSON.valueToTree(rows.subList(offset, end)));
        if (tool == Tool.listServiceEvents) result.put("acceptedQuantity", data.card.accepted());
        if (tool == Tool.listInvoices) result.put("invoiced", data.card.invoiced());
        if (tool == Tool.listPayments) result.put("provided", data.paymentsProvided);
        if (end < rows.size()) {
            String token = UUID.randomUUID().toString();
            cursors.put(token, new Cursor(tool, end));
            result.put("nextCursor", token);
        } else result.putNull("nextCursor");
        return ok(result);
    }

    private static Map<String,Object> excerpt(FindingReader.Fragment f) {
        String text = f.excerpt();
        int end = Math.min(512, text.length());
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return Map.of("evidenceId", f.id(), "source", f.sourceId(), "hash", f.sourceHash(),
                "locator", f.locator(), "excerpt", text.substring(0, end), "truncated", end < text.length());
    }

    private static Reply ok(Object value) { return new Reply(JSON.valueToTree(value), null); }
}
