package recovery;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.core.env.Environment;
import org.springframework.http.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.server.resource.introspection.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.*;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.*;

@RestController
@EnableScheduling
@DependsOnDatabaseInitialization
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class LocalApi {
    private static final String DASHBOARD = "/api/v1/dashboard";
    private static final String FINDINGS = "/api/v1/findings";
    private static final String CARD = FINDINGS + "/{findingId}";
    private static final String OVERVIEW = "/api/v1/overview";
    private static final String BREAKDOWN = CARD + "/breakdown";
    private static final String RECOVERIES = CARD + "/recoveries";
    private static final String INVESTIGATE = CARD + "/investigations";
    private static final String RESULT = "/api/v1/jobs/{jobId}/investigation";
    private static final String REVIEW = CARD + "/review";
    private static final String EVIDENCE = "/api/v1/evidence/{evidenceId}";
    private static final String APPROVAL = "/api/v1/contract-terms/{termId}/approval";
    private final DataSource db;

    LocalApi(DataSource db) throws SQLException {
        Application.requireRuntime(db);
        // Fail before accepting HTTP traffic when the local database still needs V7.
        try (var c = db.getConnection(); var query = c.createStatement()) {
            query.execute("select id from api_job where false");
            query.execute("select job_id from investigation_result where false");
            query.execute("select id from term_draft where false");
            query.execute("select revision_id from finding_review where false");
            query.execute("select allocation_id from recovery_allocation where false");
        }
        this.db = db;
    }

    // Only synthetic local accounts. Never accept identity fields from a request.
    private record Account(String sha256, String tenant, String actor, String role) {}

    static OpaqueTokenIntrospector accounts(String json) throws IOException {
        var identities = new HashMap<String, Identity>();
        for (Account account : Snapshot.JSON.readValue(json, Account[].class)) {
            var identity = new Identity(account.tenant(), account.actor(), Identity.Role.valueOf(account.role()));
            if (account.sha256() == null || !account.sha256().matches("[0-9a-f]{64}")
                    || identities.putIfAbsent(account.sha256(), identity) != null)
                throw new IllegalArgumentException("Invalid or duplicate token digest");
        }
        if (identities.isEmpty()) throw new IllegalArgumentException("No local accounts");
        return token -> {
            var user = identities.get(Snapshot.sha(token.getBytes(StandardCharsets.UTF_8)));
            if (user == null) throw new BadOpaqueTokenException("Invalid token");
            return new DefaultOAuth2AuthenticatedPrincipal(user.actor(), Map.of("identity", user),
                    List.of(new SimpleGrantedAuthority("ROLE_" + user.role().name())));
        };
    }

    record Problem(String code, String message, UUID correlationId) {
        Problem(String code, String message) { this(code, message, UUID.randomUUID()); }
    }

    private static void reject(HttpServletResponse response, int status, Problem problem) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        if (status == 401) response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        Snapshot.JSON.writeValue(response.getOutputStream(), problem);
    }

    @Bean
    JobWorker worker(Environment env) throws IOException {
        var configured = Snapshot.JSON.readValue(env.getRequiredProperty("RR_API_IDENTITIES"), Account[].class);
        return new JobWorker(db, Arrays.stream(configured).map(Account::tenant).distinct().toList());
    }

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, Environment env) throws Exception {
        var tokens = accounts(env.getRequiredProperty("RR_API_IDENTITIES"));
        AuthenticationEntryPoint unauthorized = (req, res, ex) ->
                reject(res, 401, new Problem("UNAUTHORIZED", "Authentication required"));
        return http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(c -> c.disable())
                .headers(h -> h.contentSecurityPolicy(c -> c.policyDirectives(
                        "default-src 'self'; base-uri 'none'; frame-ancestors 'none'; object-src 'none'; form-action 'none'")))
                .csrf(csrf -> csrf.ignoringRequestMatchers("/api/v1/imports", "/api/v1/runs", INVESTIGATE, APPROVAL, REVIEW, RECOVERIES))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.GET, "/index.html", "/app.js", "/app.css").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/jobs/{jobId}").hasAnyRole("ADMIN", "AUDITOR", "ANALYST")
                        .requestMatchers(HttpMethod.POST, "/api/v1/imports").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/v1/runs", INVESTIGATE).hasRole("ANALYST")
                        .requestMatchers(HttpMethod.GET, RESULT).hasAnyRole("ANALYST", "AUDITOR")
                        .requestMatchers(HttpMethod.GET, APPROVAL).hasRole("CONTROLLER")
                        .requestMatchers(HttpMethod.POST, APPROVAL, REVIEW, RECOVERIES).hasRole("CONTROLLER")
                        .requestMatchers(HttpMethod.GET, FINDINGS, CARD, EVIDENCE, DASHBOARD, OVERVIEW, BREAKDOWN)
                            .hasAnyRole("ANALYST", "CONTROLLER", "AUDITOR")
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e.authenticationEntryPoint(unauthorized)
                        .accessDeniedHandler((req, res, ex) ->
                                reject(res, 403, new Problem("FORBIDDEN", "Access denied"))))
                .oauth2ResourceServer(o -> o.authenticationEntryPoint(unauthorized)
                        .opaqueToken(t -> t.introspector(tokens)))
                .build();
    }

    private static String key(HttpServletRequest request) {
        var values = Collections.list(request.getHeaders("Idempotency-Key"));
        Snapshot.require(values.size() == 1, "IDEMPOTENCY_KEY");
        return values.get(0);
    }

    @PostMapping(value = "/api/v1/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<RecoveryService.Job> submitImport(HttpServletRequest request,
            @RequestPart(value = "snapshot", required = false) MultipartFile snapshot,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        String key = key(request);
        Snapshot.require(snapshot != null && request.getParts().size() == 1
                && snapshot.getSize() > 0 && snapshot.getSize() <= Snapshot.LIMIT, "SNAPSHOT");
        var service = new RecoveryService(db, principal.getAttribute("identity"));
        return ResponseEntity.accepted().body(service.submit(JobRequest.Kind.IMPORT, key, snapshot.getBytes()));
    }

    @PostMapping(value = "/api/v1/runs", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<RecoveryService.Job> submitRun(HttpServletRequest request,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        String key = key(request);
        var run = JobRequest.run(request.getInputStream().readNBytes(16_385));
        var service = new RecoveryService(db, principal.getAttribute("identity"));
        return ResponseEntity.accepted().body(service.submit(JobRequest.Kind.RUN, key,
                Snapshot.JSON.writeValueAsBytes(run)));
    }

    @GetMapping(APPROVAL)
    RecoveryService.ApprovalStatus approvalStatus(@PathVariable String termId, HttpServletRequest request,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        Snapshot.require(request.getParameterMap().isEmpty(), "QUERY");
        return new RecoveryService(db, principal.getAttribute("identity")).approvalStatus(FindingReader.uuid(termId));
    }

    @PostMapping(value = APPROVAL, consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String,String> approve(@PathVariable String termId, HttpServletRequest request,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        UUID id = FindingReader.uuid(termId);
        var bytes = request.getInputStream().readNBytes(16_385);
        Snapshot.require(bytes.length <= 16_384, "APPROVAL_SIZE");
        com.fasterxml.jackson.databind.JsonNode body;
        try {
            body = Snapshot.JSON.readTree(Snapshot.decode(bytes));
        } catch (IOException ex) {
            throw new Csv.Invalid("APPROVAL_REQUEST", 0);
        }
        Snapshot.require(body != null, "APPROVAL_REQUEST");
        var version = body.path("expectedVersion");
        Snapshot.require(body.isObject() && body.size() == 2 && body.path("reason").isTextual()
                && version.isIntegralNumber() && version.canConvertToLong() && version.asLong() >= 0, "APPROVAL_REQUEST");
        var service = new RecoveryService(db, principal.getAttribute("identity"));
        service.approveDraft(id, version.asLong(), body.get("reason").textValue());
        return Map.of("termId", termId, "status", "APPROVED");
    }

    @ExceptionHandler(SecurityException.class)
    ResponseEntity<Problem> forbidden() {
        return ResponseEntity.status(403).body(new Problem("FORBIDDEN", "Access denied"));
    }

    @ExceptionHandler({Csv.Invalid.class, MultipartException.class})
    ResponseEntity<Problem> invalid(Exception error) {
        String code = error instanceof Csv.Invalid invalid ? invalid.code : "SNAPSHOT";
        return switch (code) {
            case "IDEMPOTENCY_CONFLICT" -> ResponseEntity.status(409).body(new Problem("CONFLICT", "Key already used"));
            case "RECOVERY_CONFLICT", "RECONCILIATION_REQUIRED", "NOT_CONFIRMED",
                    "NOT_CANDIDATE", "STALE_VERSION", "ALREADY_APPROVED", "ALREADY_REVIEWED" -> ResponseEntity.status(409).body(new Problem("CONFLICT", code));
            case "NOT_FOUND" -> ResponseEntity.status(404).body(new Problem(code, "Resource not found"));
            default -> ResponseEntity.status(422).body(new Problem("VALIDATION_ERROR", code));
        };
    }

    @PostMapping(value = RECOVERIES, consumes = MediaType.APPLICATION_JSON_VALUE)
    FindingReader.Finding recover(@PathVariable String findingId, HttpServletRequest request,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        Snapshot.require(request.getParameterMap().isEmpty(), "QUERY");
        String key = key(request);
        var recovery = PaymentRecovery.parse(request.getInputStream().readNBytes(16_385));
        return recovery.apply(db, principal.getAttribute("identity"), findingId, key);
    }

    @PostMapping(value = REVIEW, consumes = MediaType.APPLICATION_JSON_VALUE)
    FindingReader.Finding review(@PathVariable String findingId, HttpServletRequest request,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        Snapshot.require(request.getParameterMap().isEmpty(), "QUERY");
        var review = FindingReview.parse(request.getInputStream().readNBytes(16_385));
        return review.apply(db, principal.getAttribute("identity"), findingId);
    }

    private static String period(HttpServletRequest request) {
        String[] periods = request.getParameterValues("period");
        Snapshot.require(periods != null && periods.length == 1 && request.getParameterMap().size() == 1, "PERIOD");
        return periods[0];
    }

    @GetMapping(OVERVIEW)
    Reports.Overview overview(HttpServletRequest request,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        var params = request.getParameterMap();
        Snapshot.require(params.containsKey("period") && Set.of("period", "q", "status", "offset").containsAll(params.keySet())
                && params.values().stream().allMatch(values -> values.length == 1), "QUERY");
        String offset = Objects.toString(request.getParameter("offset"), "0");
        Snapshot.require(offset.matches("[0-9]{1,9}"), "QUERY");
        return new Reports(db, principal.getAttribute("identity")).overview(request.getParameter("period"),
                Objects.toString(request.getParameter("q"), ""), Objects.toString(request.getParameter("status"), ""),
                Integer.parseInt(offset));
    }

    @GetMapping(BREAKDOWN)
    FindingReader.Breakdown breakdown(@PathVariable String findingId, HttpServletRequest request,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        var revisions = request.getParameterValues("revisionId");
        Snapshot.require(revisions != null && revisions.length == 1 && request.getParameterMap().size() == 1, "QUERY");
        return new FindingReader(db, principal.getAttribute("identity")).breakdown(findingId, revisions[0]);
    }

    @GetMapping(DASHBOARD)
    Reports.Dashboard dashboard(HttpServletRequest request,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        return new Reports(db, principal.getAttribute("identity")).dashboard(period(request));
    }

    @GetMapping(FINDINGS)
    FindingReader.FindingList findings(HttpServletRequest request,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        return new FindingReader(db, principal.getAttribute("identity")).list(period(request));
    }

    @GetMapping(CARD)
    FindingReader.Finding finding(@PathVariable String findingId, HttpServletRequest request,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        Snapshot.require(request.getParameterMap().isEmpty(), "QUERY");
        return new FindingReader(db, principal.getAttribute("identity")).get(findingId);
    }

    @GetMapping(EVIDENCE)
    FindingReader.Fragment evidence(@PathVariable String evidenceId, HttpServletRequest request,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        Snapshot.require(request.getParameterMap().isEmpty(), "QUERY");
        return new FindingReader(db, principal.getAttribute("identity")).evidence(evidenceId);
    }

    @PostMapping(INVESTIGATE)
    ResponseEntity<RecoveryService.Job> investigate(@PathVariable String findingId, HttpServletRequest request,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        Snapshot.require(request.getParameterMap().isEmpty() && request.getInputStream().read() == -1, "INVESTIGATION_REQUEST");
        var service = new RecoveryService(db, principal.getAttribute("identity"));
        return ResponseEntity.accepted().body(service.submit(JobRequest.Kind.INVESTIGATE, key(request),
                FindingReader.uuid(findingId).toString().getBytes(StandardCharsets.UTF_8)));
    }

    @GetMapping(RESULT)
    Investigations.Report investigation(@PathVariable String jobId,
            @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal) throws Exception {
        return new Investigations(db, principal.getAttribute("identity")).read(FindingReader.uuid(jobId));
    }

    @GetMapping("/api/v1/jobs/{jobId}")
    ResponseEntity<?> job(@PathVariable String jobId, @AuthenticationPrincipal OAuth2AuthenticatedPrincipal principal)
            throws Exception {
        var missing = ResponseEntity.status(404).body(new Problem("NOT_FOUND", "Job not found"));
        UUID id;
        try {
            id = UUID.fromString(jobId);
        } catch (IllegalArgumentException ex) {
            return missing;
        }
        if (!id.toString().equalsIgnoreCase(jobId)) return missing;
        var service = new RecoveryService(db, principal.getAttribute("identity"));
        var job = service.job(id);
        if (job.isEmpty()) return missing;
        return ResponseEntity.ok(job.get());
    }

    @ExceptionHandler(SQLException.class)
    ResponseEntity<Problem> unavailable() {
        return ResponseEntity.status(503).body(new Problem("UNAVAILABLE", "Storage unavailable"));
    }
}
