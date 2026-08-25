package rw.smart.ecommerce.security.audit;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import rw.smart.ecommerce.utils.response.StandardResponse;

import java.util.List;

/**
 * Read access to the security audit trail.
 *
 * ADMIN only, declared once on the class — the same reasoning as
 * {@code AccessLogController}: repeating a role check on each method is what
 * eventually leaves one of them off. STAFF is excluded deliberately. This
 * collection records who signed in from where and what they were refused, which
 * is exactly the reconnaissance material an insider would want, and operational
 * staff have no task that needs it.
 */
@RestController
@RequestMapping("/api/v1/security/events")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Security events", description = "Authentication and authorization audit trail (admin only)")
@RequiredArgsConstructor
public class SecurityEventController {

    private final SecurityEventPublisher securityEvents;

    @Operation(summary = "Most recent security events (Admin only)",
            description = "Newest first. `limit` is clamped to 500; the collection is not meant to be exported through this endpoint.")
    @GetMapping
    public ResponseEntity<StandardResponse<List<SecurityEvent>>> recent(
            @RequestParam(required = false, defaultValue = "50") int limit) {

        List<SecurityEvent> events = securityEvents.findRecent(limit);
        return ResponseEntity.ok(StandardResponse.ok(events.size() + " security event(s) retrieved", events));
    }

    @Operation(summary = "Everything one account did (Admin only)",
            description = "The first query of any incident review: sign-ins, refusals and token activity for a single principal.")
    @GetMapping("/by-principal")
    public ResponseEntity<StandardResponse<List<SecurityEvent>>> byPrincipal(
            @RequestParam String principal,
            @RequestParam(required = false, defaultValue = "50") int limit) {

        List<SecurityEvent> events = securityEvents.findByPrincipal(principal, limit);
        return ResponseEntity.ok(StandardResponse.ok(events.size() + " security event(s) retrieved", events));
    }

    @Operation(summary = "Events of one kind (Admin only)",
            description = "For example every LOGIN_FAILURE, which is how a credential-stuffing attempt becomes visible.")
    @GetMapping("/by-type")
    public ResponseEntity<StandardResponse<List<SecurityEvent>>> byType(
            @RequestParam SecurityEventType type,
            @RequestParam(required = false, defaultValue = "50") int limit) {

        List<SecurityEvent> events = securityEvents.findByType(type, limit);
        return ResponseEntity.ok(StandardResponse.ok(events.size() + " security event(s) retrieved", events));
    }
}
