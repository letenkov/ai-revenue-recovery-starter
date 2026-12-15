package recovery;

import jakarta.servlet.http.HttpServletResponse;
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
@DependsOnDatabaseInitialization
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class LocalApi {
    private final DataSource db;

    LocalApi(DataSource db) throws SQLException {
        Application.requireRuntime(db);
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
    SecurityFilterChain apiSecurity(HttpSecurity http, Environment env) throws Exception {
        var tokens = accounts(env.getRequiredProperty("RR_API_IDENTITIES"));
        AuthenticationEntryPoint unauthorized = (req, res, ex) ->
                reject(res, 401, new Problem("UNAUTHORIZED", "Authentication required"));
        return http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(c -> c.disable())
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.GET, "/api/v1/jobs/{jobId}").hasAnyRole("ADMIN", "AUDITOR")
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e.authenticationEntryPoint(unauthorized)
                        .accessDeniedHandler((req, res, ex) ->
                                reject(res, 403, new Problem("FORBIDDEN", "Access denied"))))
                .oauth2ResourceServer(o -> o.authenticationEntryPoint(unauthorized)
                        .opaqueToken(t -> t.introspector(tokens)))
                .build();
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
        var job = service.importJob(id);
        if (job.isEmpty()) return missing;
        return ResponseEntity.ok(job.get());
    }

    @ExceptionHandler(SQLException.class)
    ResponseEntity<Problem> unavailable() {
        return ResponseEntity.status(503).body(new Problem("UNAVAILABLE", "Job store unavailable"));
    }
}
