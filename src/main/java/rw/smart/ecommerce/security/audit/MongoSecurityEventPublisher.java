package rw.smart.ecommerce.security.audit;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Assembles security events and hands them to {@link SecurityEventWriter}, which
 * owns the write and the asynchrony.
 *
 * The split matters: everything that reads the HTTP request or the security
 * context has to happen here, on the request thread, because neither is visible
 * from the executor's thread. By the time an event crosses into the writer it is
 * a complete, self-contained value.
 *
 * <h2>What is deliberately not recorded</h2>
 *
 * No password, no token string, no {@code Authorization} header. An audit trail
 * containing the credential is a second copy of the credential, kept in the one
 * place designed to be retained for ninety days and read by administrators.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MongoSecurityEventPublisher implements SecurityEventPublisher {

    private static final int MAX_LIMIT = 500;
    private static final int DEFAULT_LIMIT = 50;

    /**
     * A forwarded address is a hint, not a fact — anything upstream can set it —
     * but behind a load balancer it is the only way to see past the proxy, and a
     * burst of failures from one address is the signal that separates a
     * forgotten password from an attack.
     */
    private static final String FORWARDED_FOR = "X-Forwarded-For";

    private final SecurityEventRepository securityEventRepository;
    private final SecurityEventWriter securityEventWriter;

    @Override
    public void record(SecurityEventType type, String principal, HttpServletRequest request, String detail) {
        SecurityEvent event = newEvent(type, principal, currentRole(), detail);
        applyRequest(event, request);
        securityEventWriter.write(event);
    }

    @Override
    public void recordFromContext(SecurityEventType type, String principal, String role, String detail) {
        SecurityEvent event = newEvent(type, principal, role != null ? role : currentRole(), detail);
        // A listener has no request parameter, but there is almost always one on
        // the thread; recovering it here is what keeps the path and client
        // address on events raised outside a filter.
        currentRequest().ifPresent(request -> applyRequest(event, request));
        securityEventWriter.write(event);
    }

    private SecurityEvent newEvent(SecurityEventType type, String principal, String role, String detail) {
        SecurityEvent event = new SecurityEvent();
        event.setTimestamp(Instant.now());
        event.setType(type.name());
        event.setPrincipal(principal);
        event.setRole(role);
        event.setDetail(detail);
        event.setOutcome(outcomeOf(type));
        return event;
    }

    private void applyRequest(SecurityEvent event, HttpServletRequest request) {
        if (request == null) return;

        event.setRequestPath(request.getRequestURI());
        event.setHttpMethod(request.getMethod());
        event.setClientIp(clientIpOf(request));
        event.setUserAgent(request.getHeader("User-Agent"));
    }

    @Override
    public List<SecurityEvent> findRecent(int limit) {
        return securityEventRepository.findRecent(clamp(limit));
    }

    @Override
    public List<SecurityEvent> findByPrincipal(String principal, int limit) {
        return securityEventRepository.findByPrincipal(principal, clamp(limit));
    }

    @Override
    public List<SecurityEvent> findByType(SecurityEventType type, int limit) {
        return securityEventRepository.findByType(type, clamp(limit));
    }

    /**
     * Success or failure, derived from the event type rather than passed in.
     *
     * Deriving it means the two can never disagree — no caller can record a
     * {@code LOGIN_FAILURE} marked {@code SUCCESS}, which is exactly the sort of
     * contradiction that makes an audit trail useless in the moment it is needed.
     */
    private String outcomeOf(SecurityEventType type) {
        return switch (type) {
            case LOGIN_FAILURE, TOKEN_REJECTED, ACCESS_DENIED, OAUTH2_LOGIN_FAILURE,
                 MFA_FAILED, MFA_ENROLMENT_FAILED -> "FAILURE";
            default -> "SUCCESS";
        };
    }

    private String currentRole() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) return null;

        return authentication.getAuthorities().stream()
                .findFirst()
                .map(Object::toString)
                .orElse(null);
    }

    private Optional<HttpServletRequest> currentRequest() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                ? Optional.of(attributes.getRequest())
                : Optional.empty();
    }

    /**
     * The first entry in {@code X-Forwarded-For} is the original client; the rest
     * are the proxies it passed through. Falling back to the socket address keeps
     * this correct when the application is reached directly.
     */
    private String clientIpOf(HttpServletRequest request) {
        String forwarded = request.getHeader(FORWARDED_FOR);
        if (forwarded == null || forwarded.isBlank()) return request.getRemoteAddr();

        int firstSeparator = forwarded.indexOf(',');
        return (firstSeparator < 0 ? forwarded : forwarded.substring(0, firstSeparator)).trim();
    }

    private int clamp(int limit) {
        if (limit < 1) return DEFAULT_LIMIT;
        return Math.min(limit, MAX_LIMIT);
    }
}
