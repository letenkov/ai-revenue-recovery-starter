package recovery;

import java.io.IOException;
import java.util.*;

import static recovery.ReconciliationEngine.*;
import static recovery.Snapshot.*;

record Evidence(String snapshot, String manifestHash, List<Ref> rows, Map<String,Span> terms,
                Map<String,String> hashes) {
    record Span(String file, int offset, String quote, String actor,
                @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                String locator) {
        Span(String file, int offset, String quote, String actor) {
            this(file, offset, quote, actor, null);
        }
    }

    static Span verify(Snapshot batch, String contract, String version, String quote, String actor) {
        require(!quote.isBlank(), "APPROVAL_REQUIRED");
        Account a = batch.accounts().get(contract);
        require(a != null, "NOT_FOUND");
        Term term = a.terms.stream().filter(t -> t.version().equals(version)).findFirst()
                .orElseThrow(() -> new Csv.Invalid("NOT_FOUND", 0));
        String document = batch.text(term.document());
        int start = document.indexOf(quote);
        require(start >= 0 && start == document.lastIndexOf(quote), "INVALID_SPAN");
        var source = batch.documents().get(term.document());
        return new Span(term.document(), start, quote, actor,
                source == null ? null : source.locator(term.document(), start, quote.length()));
    }

    static Evidence collect(Snapshot batch, String contract, Map<String,Span> spans, Map<String,String> digests) {
        Account account = batch.accounts().get(contract);
        Map<String,String> sources = new TreeMap<>();
        for (String file : HEADERS.keySet()) {
            if (digests.containsKey(file)) sources.put(file, digests.get(file));
        }
        for (Term term : account.terms) sources.put(term.document(), digests.get(term.document()));
        spans.forEach((version, span) -> require(span.equals(verify(batch, contract, version,
                span.quote, span.actor)), "SPAN_MISMATCH"));
        return new Evidence(batch.id(), batch.hash(), List.copyOf(account.evidence),
                Collections.unmodifiableSortedMap(new TreeMap<>(spans)), Map.copyOf(sources));
    }

    String inputHash(String contract) throws IOException {
        return sha(JSON.writeValueAsBytes(List.of(manifestHash, contract, RULE, VERSION, terms)));
    }
}
