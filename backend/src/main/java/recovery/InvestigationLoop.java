package recovery;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.*;
import java.util.function.LongSupplier;

import static recovery.InvestigationTools.Tool;
import static recovery.Snapshot.*;

/** The fixture returns requests or a proposal. Only the server can dispatch or publish. */
final class InvestigationLoop {
    record Conclusion(String status, String summary, List<String> evidence_ids,
                      List<String> unresolved_questions, String suggested_review) {}
    record Request(String tool, Map<String,String> arguments) {}
    record Turn(List<Request> calls, JsonNode proposal) {}
    interface Model {
        Turn next(String prompt, UUID finding, Map<Tool,JsonNode> observations) throws IOException;
    }
    static final String MODEL = "fixture-investigation-v1";
    static final String VERSION = "0.1";
    static final String PROMPT = prompt();
    static final String HASH = sha(PROMPT.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    private static String prompt() {
        try (var in = InvestigationLoop.class.getResourceAsStream("/investigate.md")) {
            return decode(Objects.requireNonNull(in).readAllBytes());
        } catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }

    static Conclusion manual() {
        return new Conclusion("INCONCLUSIVE", "Автоматическая проверка не дала заключения.", List.of(),
                List.of("Подтверждают ли исходные документы расхождение?"),
                "Проверьте договор, полноту выгрузки, заявки и счета вручную.");
    }

    static Turn fixture(String prompt, UUID finding, Map<Tool,JsonNode> seen) {
        var id = Map.of("findingId", finding.toString());
        if (seen.isEmpty()) return new Turn(List.of(new Request("getFinding", id)), null);
        var card = seen.get(Tool.getFinding);
        var scope = Map.of("contractId", card.get("contractId").asText(), "period", card.get("period").asText());
        if (!seen.containsKey(Tool.getCoverage))
            return new Turn(List.of(new Request("getContractTerms", scope), new Request("getCoverage", scope)), null);
        if (!seen.containsKey(Tool.listInvoices))
            return new Turn(List.of(new Request("listServiceEvents", scope), new Request("listInvoices", scope),
                    new Request("listPayments", scope)), null);
        if (!seen.containsKey(Tool.getCalculation)) {
            String span = seen.get(Tool.getContractTerms).at("/span/evidenceId").asText();
            return new Turn(List.of(new Request("getEvidence", Map.of("evidenceId", span)),
                    new Request("getCalculation", id)), null);
        }
        return new Turn(List.of(), JSON.valueToTree(assemble(seen)));
    }

    private static Conclusion assemble(Map<Tool,JsonNode> seen) {
        if (seen.size() != Tool.values().length) return manual();
        var terms = seen.get(Tool.getContractTerms);
        var coverage = seen.get(Tool.getCoverage);
        var calc = seen.get(Tool.getCalculation);
        var events = seen.get(Tool.listServiceEvents);
        var invoices = seen.get(Tool.listInvoices);
        var span = seen.get(Tool.getEvidence);
        if (!terms.path("approved").asBoolean() || !terms.path("span").equals(span)
                || span.path("truncated").asBoolean() || !terms.path("term").equals(calc.path("term"))
                || !coverage.path("service_complete").asBoolean() || !coverage.path("invoice_complete").asBoolean()
                || !"NONE".equals(coverage.path("exceptions").asText())
                || coverage.path("as_of").asText().compareTo(coverage.path("billing_due_date").asText()) < 0
                || !calc.path("potential").equals(seen.get(Tool.getFinding).path("potential"))
                || !events.path("acceptedQuantity").equals(calc.path("accepted"))
                || !invoices.path("invoiced").equals(calc.path("invoiced"))) return manual();
        var refs = new LinkedHashSet<String>();
        refs.add(terms.at("/term/evidenceId").asText());
        refs.add(span.get("evidenceId").asText());
        refs.add(coverage.get("evidenceId").asText());
        // Payments do not explain an invoice gap and are never counted as recovery.
        for (var page : List.of(events, invoices)) {
            if (page.hasNonNull("nextCursor")) return manual();
            for (var row : page.get("items")) refs.add(row.get("evidenceId").asText());
        }
        return new Conclusion("SUPPORTED", "Принято заявок — " + calc.get("accepted").asText()
                + ". По тарифу — " + calc.get("expected").asText() + " ₽. Выставлено — "
                + calc.get("invoiced").asText() + " ₽. Расхождение — " + calc.get("potential").asText()
                + " ₽ без НДС.", List.copyOf(refs), List.of(),
                "Сверьте тариф и сроки выставления счетов. Проверьте дубли, допсоглашения и исключения. "
                + "Платежи не уменьшают расхождение. Решение принимает контролёр.");
    }

    record Result(Conclusion conclusion, String outcome, int turns, int tokens, long elapsed,
                  List<InvestigationTools.Trace> traces) {}
    private final InvestigationData data;
    private final LongSupplier clock;
    private final long start;
    private final InvestigationTools tools;
    private int turns, tokens;

    InvestigationLoop(InvestigationData data, LongSupplier clock, long start) {
        this.data = data;
        this.clock = clock;
        this.start = start;
        tools = new InvestigationTools(data, clock);
    }

    private void checkTime() {
        require(clock.getAsLong() - start < 60_000_000_000L, "TIME_LIMIT");
    }

    // Local mock has no billable provider. Count each UTF-8 byte as one budget unit.
    private void charge(Object message) throws IOException {
        int count = JSON.writeValueAsBytes(message).length;
        require(count <= 12000 - tokens, "TOKEN_LIMIT");
        tokens += count;
    }

    Result run(Model model) {
        var seen = new EnumMap<Tool,JsonNode>(Tool.class);
        try {
            charge(PROMPT);
            charge(data.card.findingId());
            while (turns < 6) {
                checkTime();
                turns++;
                var copy = new EnumMap<Tool,JsonNode>(Tool.class);
                seen.forEach((tool, node) -> copy.put(tool, node.deepCopy()));
                var turn = model.next(PROMPT, data.card.findingId(), copy);
                checkTime();
                require(turn != null && turn.calls() != null, "INVALID_TURN");
                charge(turn);
                if (turn.proposal() != null) {
                    require(turn.calls().isEmpty(), "INVALID_TURN");
                    var verified = assemble(seen);
                    if (!"SUPPORTED".equals(verified.status())) return finish(manual(), "INSUFFICIENT");
                    // Reject extra fields, invented amounts, foreign, missing or duplicate references.
                    require(verified.evidence_ids().stream().allMatch(data.evidence::containsKey)
                            && turn.proposal().equals(JSON.valueToTree(verified)), "INVALID_PROPOSAL");
                    checkTime();
                    return finish(verified, "SUPPORTED");
                }
                require(!turn.calls().isEmpty(), "MODEL_REFUSAL");
                for (var request : turn.calls()) {
                    checkTime();
                    var reply = tools.call(request.tool(), JSON.writeValueAsBytes(request.arguments()));
                    if (reply.error() != null) return finish(manual(), reply.error().name());
                    charge(reply);
                    seen.put(Tool.valueOf(request.tool()), reply.data());
                }
            }
            return finish(manual(), "TURN_LIMIT");
        } catch (Csv.Invalid e) {
            return finish(manual(), e.code);
        } catch (IOException | RuntimeException e) {
            return finish(manual(), "MODEL_FAILURE");
        }
    }

    private Result finish(Conclusion conclusion, String outcome) {
        return new Result(conclusion, outcome, turns, tokens, clock.getAsLong() - start, tools.traces());
    }
}
