package recovery;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.math.BigDecimal;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;

import static recovery.ReconciliationEngine.*;

record Snapshot(String id, YearMonth period, String hash, Map<String,byte[]> files,
                Map<String,Account> accounts, Map<String,ContractText> documents) {
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    static final int LIMIT = 25_000_000;
    static final String MANIFEST = "manifest.json";
    static final Map<String,String> HEADERS = Map.of(
            "contracts.csv", "contract_id,version_id,effective_from,effective_to_exclusive,base_fee,included_qty,overage_price,currency,approval_status,document_ref",
            "coverage.csv", "contract_id,period,service_complete,invoice_complete,as_of,billing_due_date,exceptions,attested_by",
            "service_events.csv", "event_id,contract_id,period,quantity,status",
            "invoices.csv", "invoice_id,contract_id,period,amount,status",
            "payments.csv", "payment_id,invoice_id,amount,paid_at");

    record Ref(String file, int row) {}
    static final class Account {
        final List<Term> terms = new ArrayList<>();
        final List<Event> events = new ArrayList<>();
        final List<Invoice> invoices = new ArrayList<>();
        final List<Ref> evidence = new ArrayList<>();
        Coverage coverage;

        Input input(YearMonth period, Set<String> approved) {
            return new Input(period, terms, approved, coverage, events, invoices);
        }
    }

    static String sha(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static String decode(byte[] data) {
        try {
            String result = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
            require(!result.contains("\0"), "NUL");
            return result;
        } catch (CharacterCodingException e) { throw new Csv.Invalid("UTF8", 0); }
    }

    static byte[] read(Path root, String name) throws IOException {
        Path path = root.resolve(name);
        require(!Files.isSymbolicLink(path.getParent()) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS), "FILE");
        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = stream.readNBytes(LIMIT + 1);
            require(data.length <= LIMIT, "FILE_SIZE");
            return data;
        }
    }

    static void checkName(String name) {
        require(HEADERS.containsKey(name) || name.matches("contracts/[^/\\\\]+\\.(md|pdf|docx)")
                    || name.equals("expected.csv") || name.equals("evals.jsonl"), "FILE_NAME");
    }

    static Snapshot load(Path root, String tenant) throws IOException {
        byte[] manifest = read(root, MANIFEST);
        Map<String,byte[]> files = new TreeMap<>();
        files.put(MANIFEST, manifest);
        var names = metadata(manifest, tenant).path("files").fieldNames();
        long total = manifest.length;
        while (names.hasNext()) {
            String name = names.next();
            checkName(name);
            byte[] data = read(root, name);
            total += data.length;
            require(total <= 100_000_000, "BATCH_SIZE");
            files.put(name, data);
        }
        return parse(files, tenant);
    }

    private static JsonNode metadata(byte[] data, String tenant) {
        try {
            JsonNode m = JSON.readTree(decode(data));
            require(m != null && "0.1".equals(m.path("schema_version").textValue())
                    && m.path("synthetic").isBoolean() && m.path("synthetic").booleanValue()
                    && tenant.equals(m.path("tenant").textValue()) && m.path("files").isObject()
                    && m.path("snapshot_id").isTextual() && !m.path("snapshot_id").asText().isBlank()
                    && !m.path("snapshot_id").asText().contains("\0"), "MANIFEST");
            require(m.path("period").asText().matches("[0-9]{4}-[0-9]{2}"), "MANIFEST_PERIOD");
            return m;
        } catch (IOException e) { throw new Csv.Invalid("MANIFEST_JSON", 0); }
    }

    static Snapshot parse(Map<String,byte[]> files, String tenant) {
        return parse(files, tenant, null);
    }

    String text(String name) {
        return name.endsWith(".md") ? decode(files.get(name)) : documents.get(name).text();
    }

    static Snapshot parse(Map<String,byte[]> files, String tenant, Map<String,ContractText> stored) {
        byte[] manifest = files.get(MANIFEST);
        require(manifest != null, "MANIFEST");
        JsonNode m = metadata(manifest, tenant);
        var digests = m.path("files");
        require(files.size() == digests.size() + 1, "FILES");
        digests.properties().forEach(entry -> {
            byte[] content = files.get(entry.getKey());
            require(content != null && sha(content).equals(entry.getValue().textValue()), "HASH");
        });
        YearMonth period;
        LocalDate cutoff;
        try {
            period = YearMonth.parse(m.get("period").asText());
        } catch (DateTimeException e) {
            throw new Csv.Invalid("MANIFEST_PERIOD", 0);
        }
        try {
            cutoff = date(m.path("as_of").asText());
        } catch (DateTimeException | Csv.Invalid e) {
            throw new Csv.Invalid("MANIFEST_AS_OF", 0);
        }
        var documents = new TreeMap<String,ContractText>();
        long total = 0;
        for (String name : files.keySet()) {
            if (name.equals(MANIFEST)) continue;
            checkName(name);
            if (!name.endsWith(".pdf") && !name.endsWith(".docx")) continue;
            var text = stored == null ? ContractText.extract(name, files.get(name)) : stored.get(name);
            require(text != null, "MISSING_DOCUMENT_TEXT");
            total += text.text().length();
            require(total <= 10_000_000, "DOCUMENT_SIZE");
            documents.put(name, text);
        }
        var snapshot = new Snapshot(m.get("snapshot_id").asText(), period, sha(manifest), files, new TreeMap<>(), Map.copyOf(documents));
        var invoices = new HashMap<String,Account>();
        for (String file : List.of("contracts.csv","coverage.csv","service_events.csv","invoices.csv","payments.csv")) {
            if (file.equals("payments.csv") && !files.containsKey(file)) continue;
            require(files.containsKey(file), "MISSING_" + file);
            List<String> header = List.of(HEADERS.get(file).split(","));
            Map<List<String>,List<String>> seen = new HashMap<>();
            try {
                Csv.read(decode(files.get(file)), header.size(), (row, fields) -> {
                    try {
                        if (row == 1) {
                            require(fields.equals(header), "HEADER");
                            return;
                        }
                        boolean pair = file.equals("contracts.csv") || file.equals("coverage.csv");
                        List<String> key = fields.subList(0, pair ? 2 : 1);
                        var old = seen.putIfAbsent(key, fields);
                        if (old != null) {
                            require(old.equals(fields), "DUPLICATE_CONFLICT");
                            return;
                        }
                        snapshot.add(file, row, fields, cutoff, invoices);
                    } catch (Csv.Invalid e) { throw new Csv.Invalid(e.code, row); }
                    catch (DateTimeException | NumberFormatException e) { throw new Csv.Invalid("FORMAT", row); }
                });
                if (seen.isEmpty()) {
                    require(!file.equals("contracts.csv") && !file.equals("coverage.csv"), "NO_SCOPE");
                    for (Account a : snapshot.accounts.values()) {
                        require(a.coverage != null && !a.coverage.owner().isBlank(), "NO_ATTESTATION");
                        if (file.equals("service_events.csv")) require(a.coverage.services(), "EMPTY_SERVICES");
                        if (file.equals("invoices.csv")) require(a.coverage.invoices(), "EMPTY_INVOICES");
                    }
                }
            } catch (Csv.Invalid e) { throw new Csv.Invalid(file + "/" + e.code, e.row); }
        }
        return snapshot;
    }

    private void add(String file, int row, List<String> f, LocalDate cutoff, Map<String,Account> invoices) {
        String first = f.get(0), second = f.get(1);
        require(!first.isBlank() && !second.isBlank(), "KEY");
        Account a;
        if (file.equals("contracts.csv")) {
            a = accounts.computeIfAbsent(first, ignored -> new Account());
            LocalDate from = date(f.get(2)), until = date(f.get(3));
            require(from.isBefore(until) && "RUB".equals(f.get(7)), "TERM");
            require(Set.of("APPROVED","PENDING").contains(f.get(8)), "APPROVAL");
            String doc = f.get(9);
            require(doc.startsWith("contracts/") && files.containsKey(doc)
                    && (documents.containsKey(doc) || !decode(files.get(doc)).isBlank()), "DOCUMENT");
            a.terms.add(new Term(second, from, until, money(f.get(4)), qty(f.get(5)), money(f.get(6)), doc));
        } else if (file.equals("payments.csv")) {
            a = invoices.get(second);
            require(a != null, "INVOICE_REF");
            money(f.get(2));
            date(f.get(3));
        } else if (file.equals("coverage.csv")) {
            a = accounts.get(first);
            require(a != null && period.toString().equals(second), "SCOPE");
            require(cutoff.equals(date(f.get(4))), "CUTOFF");
            require(Set.of("NONE","UNRESOLVED").contains(f.get(6)), "EXCEPTIONS");
            a.coverage = new Coverage(flag(f.get(2)), flag(f.get(3)), cutoff, date(f.get(5)), f.get(6), f.get(7));
        } else {
            a = accounts.get(second);
            require(a != null && period.toString().equals(f.get(2)), "SCOPE");
            if (file.equals("service_events.csv")) {
                require(Set.of("ACCEPTED","CANCELLED","UNKNOWN").contains(f.get(4)), "EVENT_STATUS");
                a.events.add(new Event(qty(f.get(3)), f.get(4)));
            } else {
                a.invoices.add(new Invoice(money(f.get(3)), f.get(4)));
                invoices.put(first, a);
            }
        }
        a.evidence.add(new Ref(file, row));
    }

    static void require(boolean valid, String code) {
        if (!valid) throw new Csv.Invalid(code, 0);
    }
    private static LocalDate date(String s) {
        require(s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"), "DATE");
        return LocalDate.parse(s);
    }
    private static boolean flag(String s) {
        require(s.equals("true") || s.equals("false"), "BOOLEAN");
        return Boolean.parseBoolean(s);
    }
    private static long qty(String s) {
        require(s.matches("[0-9]+"), "QUANTITY");
        return Long.parseLong(s);
    }
    private static BigDecimal money(String s) {
        require(s.matches("[0-9]+(\\.[0-9]{1,2})?"), "MONEY");
        BigDecimal value = new BigDecimal(s).setScale(2);
        require(value.precision() <= 19, "MONEY_RANGE");
        return value;
    }
}
