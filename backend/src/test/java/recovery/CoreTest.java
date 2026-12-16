package recovery;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;
import static recovery.ReconciliationEngine.*;
import static recovery.Snapshot.*;

class CoreTest {
    static final Path ROOT = Path.of("../fixtures");
    Snapshot batch;
    Account account;

    @BeforeEach void load() throws Exception {
        batch = Snapshot.load(ROOT, "DEMO");
        account = batch.accounts().get("C-A");
    }

    static void golden(Map<String,Result> results) throws Exception {
        var ids = new HashSet<String>();
        Csv.read(Files.readString(ROOT.resolve("expected.csv")), 6, (row, fields) -> {
            if (row == 1) return;
            String id = fields.get(0);
            assertTrue(ids.add(id));
            var r = results.get(id);
            assertEquals(fields, List.of(id, r.outcome().name(), Objects.toString(r.expected(), ""),
                    Objects.toString(r.invoiced(), ""), Objects.toString(r.gap(), ""), r.reason()));
        });
        assertEquals(8, ids.size());
        assertEquals(ids, results.keySet());
    }

    @Test void allGoldenFields() throws Exception {
        Map<String,Result> results = new HashMap<>();
        batch.accounts().forEach((id, a) -> results.put(id,
                evaluate(a.input(batch.period(), Set.of(id + "-V1")))));
        golden(results);
    }

    @Test void approvalIsExternal() {
        assertEquals("TERM_NOT_APPROVED", evaluate(account.input(batch.period(), Set.of())).reason());
    }

    private Result result() {
        return evaluate(account.input(batch.period(), Set.of("C-A-V1")));
    }

    @Test void exclusiveBoundaryAndOverlappingAmendment() {
        var t = account.terms.remove(0);
        var start = batch.period().atDay(1);
        var end = start.plusMonths(1);
        account.terms.add(new Term(t.version(), start, end, t.base(), t.included(), t.price(), t.document()));
        account.terms.add(new Term("next", end, end.plusMonths(1), t.base(), 1, t.price(), t.document()));
        assertEquals(Outcome.CANDIDATE, result().outcome());
        account.terms.add(new Term("partial", start.plusDays(2), end, t.base(), 0, t.price(), t.document()));
        assertEquals("VERSION_COUNT", result().reason());
    }

    @Test void statusesAndUnknowns() {
        account.events.add(new Event(1000, "CANCELLED"));
        account.invoices.add(new Invoice(new BigDecimal("17500.00"), "ACTIVE"));
        assertEquals(new BigDecimal("100000.00"), result().gap());
        account.invoices.add(new Invoice(BigDecimal.ZERO, "DRAFT"));
        assertEquals("UNKNOWN_INVOICE", result().reason());
        account.events.add(new Event(0, "UNKNOWN"));
        assertNull(result().expected());
        assertEquals("UNKNOWN_EVENT", result().reason());
    }

    @Test void cutoffAndScope() {
        var date = account.coverage.due();
        account.coverage = new Coverage(true,true,date,date,"NONE","owner");
        assertEquals(Outcome.CANDIDATE, result().outcome());
        account.coverage = new Coverage(true,true,date,date.plusDays(1),"NONE","owner");
        assertEquals("BEFORE_BILLING_DATE", result().reason());
        account.coverage = new Coverage(true,true,date,date,"UNRESOLVED","owner");
        assertEquals("UNRESOLVED_EXCEPTION", result().reason());
        account.coverage = null;
        assertNull(result().gap());
    }

    @Test void roundingAtEndOnly() {
        var t = account.terms.remove(0);
        account.terms.add(new Term(t.version(), t.from(), t.until(), BigDecimal.ZERO,
                144, new BigDecimal("0.005"), t.document()));
        assertEquals(new BigDecimal("0.02"), result().expected());
    }

    @Test void unknownTenantOrDamagedFile() {
        assertThrows(Csv.Invalid.class, () -> Snapshot.load(ROOT,"OTHER"));
        batch.files().get("contracts/C-A.md")[0]++;
        assertThrows(Csv.Invalid.class, () -> parse(batch.files(),"DEMO"));
    }

    @ParameterizedTest
    @CsvSource({
        "period,2026-13,MANIFEST_PERIOD",
        "period,2026-1,MANIFEST_PERIOD",
        "as_of,2026-02-30,MANIFEST_AS_OF",
        "as_of,2026/12/15,MANIFEST_AS_OF"
    })
    void invalidManifestDates(String field, String value, String code) throws Exception {
        var files = batch.files();
        var manifest = (ObjectNode) JSON.readTree(files.get(MANIFEST));
        files.put(MANIFEST, JSON.writeValueAsBytes(manifest.put(field, value)));
        var error = assertThrows(Csv.Invalid.class, () -> parse(files, "DEMO"));
        assertEquals(code, error.code);
        assertEquals(0, error.row);
    }

    @Test void missingManifestAndEscapedNulInSnapshotId() throws Exception {
        var files = batch.files();
        var manifest = (ObjectNode) JSON.readTree(files.remove(MANIFEST));
        assertEquals("MANIFEST", assertThrows(Csv.Invalid.class, () -> parse(files, "DEMO")).code);
        files.put(MANIFEST, JSON.writeValueAsBytes(manifest.put("snapshot_id", "bad\0id")));
        assertEquals("MANIFEST", assertThrows(Csv.Invalid.class, () -> parse(files, "DEMO")).code);
    }

    static void change(Map<String,byte[]> files, String file, String text) throws Exception {
        var m = (ObjectNode) JSON.readTree(files.get(MANIFEST));
        files.put(file, text.getBytes(StandardCharsets.UTF_8));
        ((ObjectNode)m.get("files")).put(file, sha(files.get(file)));
        files.put(MANIFEST, JSON.writeValueAsBytes(m));
    }

    @ParameterizedTest
    @CsvSource({
        "contracts.csv,RUB,USD,TERM",
        "contracts.csv,150000.00,-1.00,MONEY",
        "contracts.csv,150000.00,1.005,MONEY",
        "contracts.csv,2026-01-01,2026-02-30,FORMAT",
        "invoices.csv,C-A,missing,SCOPE",
        "payments.csv,I-A,missing,INVOICE_REF",
        "service_events.csv,147,1.5,QUANTITY",
        "coverage.csv,2026-11,2026-10,SCOPE",
        "coverage.csv,true,yes,BOOLEAN"
    })
    void invalidRows(String file, String old, String bad, String code) throws Exception {
        change(batch.files(),file,decode(batch.files().get(file)).replace(old,bad));
        var error = assertThrows(Csv.Invalid.class, () -> parse(batch.files(),"DEMO"));
        assertEquals(2,error.row);
        assertEquals(file + "/" + code,error.code);
    }

    @Test void exactDuplicatesAndConflicts() throws Exception {
        String name = "service_events.csv";
        String lines = decode(batch.files().get(name));
        change(batch.files(),name,lines + "S-A,C-A,2026-11,147,ACCEPTED\n");
        assertEquals(1,parse(batch.files(),"DEMO").accounts().get("C-A").events.size());
        change(batch.files(),name,lines + "S-A,C-A,2026-11,148,ACCEPTED\n");
        assertThrows(Csv.Invalid.class, () -> parse(batch.files(),"DEMO"));
    }

    @Test void emptyAttestedInvoicesAndNoPayments() throws Exception {
        var files = batch.files();
        var m = JSON.readTree(files.get(MANIFEST));
        ((ObjectNode)m.get("files")).remove("payments.csv");
        files.remove("payments.csv");
        files.put(MANIFEST,JSON.writeValueAsBytes(m));
        change(files,"invoices.csv",HEADERS.get("invoices.csv"));
        account = parse(files,"DEMO").accounts().get("C-A");
        assertEquals(new BigDecimal("0.00"),result().invoiced());
        change(files,"coverage.csv",decode(files.get("coverage.csv")).replace("true,true","true,false"));
        assertThrows(Csv.Invalid.class, () -> parse(files,"DEMO"));
    }

    @Test void csvEscapingAndInvalidEncoding() {
        Csv.read("\"a,b\",\"z\"\"\nx\"\r\n",2,(row,f) -> assertEquals(List.of("a,b","z\"\nx"),f));
        assertThrows(Csv.Invalid.class, () -> Csv.read("\"a\"x,b",2,(row,f) -> fail()));
        assertThrows(Csv.Invalid.class, () -> decode(new byte[]{(byte)0xff}));
    }

    @Test void excerptsPreserveLogicalCsvRows() {
        String row = "\"two\nlines\",\"a\"\"b\"";
        String csv = "x,y\r\n" + row + "\r\nlast,record";
        assertEquals(row, Csv.excerpt(csv, 2, 2));
        assertEquals("last,record", Csv.excerpt(csv, 2, 3));
        assertThrows(Csv.Invalid.class, () -> Csv.excerpt(csv, 2, 4));
    }

    @Test void reviewRequiresExactTypesAndNoDuplicateFields() throws Exception {
        var request = JSON.createObjectNode().put("decision", "CONFIRM").put("expectedVersion", 0)
                .put("confirmedAmount", "0.01").put("reason", "Checked");
        var review = FindingReview.parse(JSON.writeValueAsBytes(request));
        assertEquals(new BigDecimal("0.01"), review.confirmedAmount());
        assertThrows(SecurityException.class, () -> review.apply(null,
                new Identity("DEMO", "analyst", Identity.Role.ANALYST), "unknown"));
        for (var bad : List.of(request.deepCopy().put("expectedVersion", "0"),
                request.deepCopy().put("expectedVersion", -1), request.deepCopy().put("expectedVersion", 0.1),
                request.deepCopy().put("decision", "REJECT"), request.deepCopy().put("confirmedAmount", "0.00"),
                request.deepCopy().put("decision", "AUTO"), request.deepCopy().put("confirmedAmount", 1),
                request.deepCopy().putNull("reason"), request.deepCopy().without("confirmedAmount")))
            assertThrows(Csv.Invalid.class, () -> FindingReview.parse(JSON.writeValueAsBytes(bad)));
        for (String bad : List.of("", "null", request + "{}", "{\"decision\":\"REJECT\"," + request.toString().substring(1)))
            assertThrows(Csv.Invalid.class, () -> FindingReview.parse(bad.getBytes(StandardCharsets.UTF_8)));
        assertThrows(Csv.Invalid.class, () -> FindingReview.parse(new byte[16_385]));
    }

    @Test void recoveryValidatesFieldsBeforeDatabaseAccess() throws Exception {
        var request = JSON.createObjectNode().put("paymentId", "payment").put("allocationId", "part")
                .put("amount", "0.01").put("expectedVersion", 1).put("reason", "Checked");
        var valid = PaymentRecovery.parse(JSON.writeValueAsBytes(request));
        assertEquals(new BigDecimal("0.01"), valid.amount());
        assertThrows(SecurityException.class, () -> valid.apply(null,
                new Identity("DEMO", "actor", Identity.Role.ANALYST), "id", "key"));
        for (var bad : List.of(request.deepCopy().put("amount", 1), request.deepCopy().put("amount", "0.00"),
                request.deepCopy().put("amount", "-1.00"), request.deepCopy().put("amount", "1.001"),
                request.deepCopy().put("paymentId", " "), request.deepCopy().put("allocationId", ""),
                request.deepCopy().put("expectedVersion", -1), request.deepCopy().put("expectedVersion", "1"),
                request.deepCopy().put("reason", " "), request.deepCopy().put("tenant", "foreign")))
            assertThrows(Csv.Invalid.class, () -> PaymentRecovery.parse(JSON.writeValueAsBytes(bad)));
        assertThrows(Csv.Invalid.class, () -> PaymentRecovery.parse(new byte[16_385]));
    }

    @Test void roleDeniedBeforeDatabase() {
        assertThrows(SecurityException.class, () -> new FindingReader(null, new Identity("DEMO","admin",Identity.Role.ADMIN)));
        var service = new RecoveryService(null, new Identity("DEMO","admin",Identity.Role.ADMIN));
        assertThrows(SecurityException.class, () -> service.approve("s","c","v","quote","reason"));
        assertThrows(SecurityException.class, () -> service.reconcile("s"));
    }
    @Test void provenanceAndApprovalChangeHash() throws Exception {
        var hashes = new HashMap<String,String>();
        batch.files().forEach((file,data) -> hashes.put(file,sha(data)));
        String quote = "Ежемесячная стоимость 150000.00 RUB включает 100 принятых заявок.";
        var span = Evidence.verify(batch,"C-A","C-A-V1",quote,"reviewer");
        var spans = Map.of("C-A-V1",span);
        var evidence = Evidence.collect(batch,"C-A",spans,hashes);
        assertEquals(quote,decode(batch.files().get(span.file())).substring(span.offset(),span.offset()+quote.length()));
        assertEquals(hashes.get("contracts/C-A.md"),evidence.hashes().get(span.file()));
        assertTrue(evidence.rows().contains(new Ref("service_events.csv",2)));
        assertFalse(evidence.hashes().containsKey("contracts/C-B.md"));
        assertTrue(JSON.writeValueAsString(evidence).contains(quote));
        String hash = evidence.inputHash("C-A");
        assertEquals(hash,Evidence.collect(batch,"C-A",spans,hashes).inputHash("C-A"));
        assertNotEquals(hash,Evidence.collect(batch,"C-A",Map.of(),hashes).inputHash("C-A"));
        assertNotEquals(hash,evidence.inputHash("C-B"));
    }

    @Test void rejectsMissingAmbiguousOrTamperedQuotes() {
        for (String text : List.of("invented","RUB"," ")) {
            assertThrows(Csv.Invalid.class, () -> Evidence.verify(batch,"C-A","C-A-V1",text,"actor"));
        }
        var span = new Evidence.Span("contracts/C-A.md",0,"Тарификация","actor");
        assertThrows(Csv.Invalid.class, () -> Evidence.collect(batch,"C-A",Map.of("C-A-V1",span),Map.of()));
    }

    @Test void cannotTraverseManifestPaths(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        var manifest = JSON.readTree(batch.files().get(MANIFEST));
        var entries = (ObjectNode)manifest.get("files");
        entries.removeAll();
        entries.put("contracts/../../private.md","ignored");
        Files.write(root.resolve(MANIFEST),JSON.writeValueAsBytes(manifest));
        var error = assertThrows(Csv.Invalid.class, () -> Snapshot.load(root,"DEMO"));
        assertEquals("FILE_NAME",error.code);
    }
}
