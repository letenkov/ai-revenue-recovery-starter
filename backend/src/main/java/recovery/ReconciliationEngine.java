package recovery;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;

public final class ReconciliationEngine {
    static final String RULE = "UNDERBILLING";
    static final String VERSION = "BR-0.1/engine-1";

    record Term(String version, LocalDate from, LocalDate until, BigDecimal base,
                long included, BigDecimal price, String document) {}
    record Coverage(boolean services, boolean invoices, LocalDate cutoff,
                    LocalDate due, String exceptions, String owner) {}
    record Event(long quantity, String status) {}
    record Invoice(BigDecimal amount, String status) {}
    record Input(YearMonth period, List<Term> terms, Set<String> approved, Coverage coverage,
                 List<Event> events, List<Invoice> invoices) {}
    enum Outcome { BLOCKED, CLEAR, CANDIDATE, OVERBILLED_OUT_OF_SCOPE }
    record Result(Outcome outcome, BigDecimal expected, BigDecimal invoiced, BigDecimal gap,
                  String reason, Long accepted) {
        static Result blocked(String reason) {
            return new Result(Outcome.BLOCKED, null, null, null, reason, null);
        }
    }

    static Result evaluate(Input input) {
        LocalDate start = input.period.atDay(1);
        LocalDate end = start.plusMonths(1);
        var versions = input.terms.stream()
                .filter(t -> t.from.isBefore(end) && t.until.isAfter(start)).toList();
        if (versions.size() != 1) return Result.blocked("VERSION_COUNT");
        Term term = versions.get(0);
        if (term.from.isAfter(start) || term.until.isBefore(end))
            return Result.blocked("VERSION_NOT_FULL_PERIOD");
        if (!input.approved.contains(term.version)) return Result.blocked("TERM_NOT_APPROVED");

        Coverage c = input.coverage;
        if (c == null || !c.services || !c.invoices || c.owner.isBlank())
            return Result.blocked("INCOMPLETE_COVERAGE");
        if (c.cutoff.isBefore(c.due)) return Result.blocked("BEFORE_BILLING_DATE");
        if (!"NONE".equals(c.exceptions)) return Result.blocked("UNRESOLVED_EXCEPTION");

        long quantity = 0;
        boolean cancelled = false;
        for (Event event : input.events) {
            switch (event.status) {
                case "ACCEPTED" -> {
                    if (Long.MAX_VALUE - quantity < event.quantity) return Result.blocked("QUANTITY_RANGE");
                    quantity += event.quantity;
                }
                case "CANCELLED" -> cancelled = true;
                default -> { return Result.blocked("UNKNOWN_EVENT"); }
            }
        }
        BigDecimal billed = BigDecimal.ZERO.setScale(2);
        boolean active = false;
        boolean voided = false;
        for (Invoice invoice : input.invoices) {
            switch (invoice.status) {
                case "ACTIVE" -> {
                    billed = billed.add(invoice.amount);
                    active = true;
                }
                case "VOID" -> voided = true;
                default -> { return Result.blocked("UNKNOWN_INVOICE"); }
            }
        }
        BigDecimal excess = BigDecimal.valueOf(Math.max(0, quantity - term.included));
        BigDecimal expected = term.base.add(excess.multiply(term.price)).setScale(2, RoundingMode.HALF_UP);
        if (expected.precision() > 19 || billed.precision() > 19) return Result.blocked("AMOUNT_RANGE");
        BigDecimal gap = expected.subtract(billed);
        if (gap.signum() < 0)
            return new Result(Outcome.OVERBILLED_OUT_OF_SCOPE, expected, billed, gap, "OUT_OF_SCOPE", quantity);
        if (gap.signum() > 0) {
            String reason = !active ? "NO_INVOICE_COMPLETE_EXPORT"
                    : billed.compareTo(term.base) == 0 ? "OVERAGE_NOT_BILLED" : "UNDERBILLED";
            return new Result(Outcome.CANDIDATE, expected, billed, gap, reason, quantity);
        }
        String reason = cancelled ? "CANCELLED_EXCLUDED" : voided ? "VOID_EXCLUDED" : "PAYMENT_NOT_RELEVANT";
        return new Result(Outcome.CLEAR, expected, billed, gap, reason, quantity);
    }
}
