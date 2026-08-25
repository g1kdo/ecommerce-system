package rw.smart.ecommerce.security.audit;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import rw.smart.ecommerce.config.AsyncConfig;

/**
 * The asynchronous boundary for security-event writes.
 *
 * This is a bean of its own rather than a method on
 * {@link MongoSecurityEventPublisher} for a mechanical reason: {@code @Async} is
 * applied by a proxy, and a proxy only sees calls that arrive from outside. A
 * publisher calling its own {@code @Async} method would run it on the request
 * thread and the annotation would do nothing at all — silently, which is the
 * worst way for it not to work.
 *
 * <b>It must not add latency.</b> Something is recorded on every failed login,
 * every rejected token and every authorization denial. A synchronous insert
 * would charge each of those a MongoDB round trip before the 401 could be
 * written. The executor is the bounded, discard-on-full one the access log
 * already uses: if auditing cannot keep up, the right outcome is to lose audit
 * lines, not to slow the application down.
 *
 * <b>It must not be able to fail the request.</b> An unreachable document store
 * should cost the operator a warning, not the customer their sign-in. The write
 * is wrapped, and on failure the whole event is re-emitted to the application
 * log — which is why that log line carries every field rather than just the
 * error. The record survives somewhere even when Mongo does not.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SecurityEventWriter {

    private final SecurityEventRepository securityEventRepository;

    @Async(AsyncConfig.ACCESS_LOG_EXECUTOR)
    public void write(SecurityEvent event) {
        try {
            securityEventRepository.insert(event);
        } catch (RuntimeException e) {
            log.warn("Security event could not be persisted, falling back to the log: "
                            + "type={} principal={} role={} path={} ip={} outcome={} detail={} ({})",
                    event.getType(), event.getPrincipal(), event.getRole(), event.getRequestPath(),
                    event.getClientIp(), event.getOutcome(), event.getDetail(), e.getMessage());
        }
    }
}
