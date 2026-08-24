package rw.smart.ecommerce.utils.aspect;

import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.AfterThrowing;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.aspectj.lang.annotation.Pointcut;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.StringJoiner;

/**
 * One place that logs what the service layer was asked to do.
 *
 * This replaces the {@code @Slf4j} field and the hand-written
 * {@code log.debug("Deleted category {}", id)} that had accumulated in five
 * service classes. Those lines all said the same thing in slightly different
 * words — here is the method, here are its arguments — and each one was a chance
 * to forget, to phrase it differently, or to log a value that should not be
 * logged.
 *
 * <h4>Its relationship to {@link ExecutionTimeAspect}</h4>
 *
 * Same pointcut, different question. That one measures <em>how long</em> and
 * writes the access-log document; this one records <em>what</em> — the
 * arguments, the shape of the result, and the exception if there was one. They
 * are kept apart because a change to the timing threshold has nothing to do with
 * what gets redacted, and merging them would produce one advice with two
 * unrelated reasons to change.
 *
 * {@code @Order} makes this the outer of the two, so the "entering" line appears
 * before the timer starts and the timing it reports stays a measurement of the
 * service rather than of the logging around it.
 *
 * <h4>Why the logger is resolved per class</h4>
 *
 * A single logger named after this aspect would put every line under
 * {@code MethodLoggingAspect}, which makes {@code logging.level} useless: you
 * could turn service logging on or off, and nothing in between. Resolving a
 * logger for the advised class instead keeps the category tree intact, so
 * {@code logging.level.rw.smart.ecommerce.core.order=DEBUG} still means what a
 * reader expects it to mean.
 *
 * <h4>Why controllers are not advised</h4>
 *
 * They are thin by design — every method delegates to a service and maps the
 * result. Advising them would double every line for no new information, and
 * proxying {@code @Controller} beans is not free of risk around parameter-name
 * discovery. The transport is already recorded: {@code ExecutionTimeAspect}
 * captures the request path and HTTP method on the access-log document.
 */
@Slf4j
@Aspect
@Component
@Order(1)
public class MethodLoggingAspect {

    /**
     * The service layer, minus the component that writes access logs — advising
     * the thing that records the logs would recurse on every call, the same
     * reason {@link ExecutionTimeAspect} excludes it.
     */
    @Pointcut("within(rw.smart.ecommerce.core..service.impl..*) "
            + "&& !within(rw.smart.ecommerce.core.log.service.impl.AccessLogServiceImpl)")
    public void serviceLayer() {
        // pointcut declaration only
    }

    @Before("serviceLayer()")
    public void logEntry(JoinPoint joinPoint) {
        Logger logger = loggerFor(joinPoint);
        // Guarded because building the argument list allocates, and on a cache
        // hit at INFO that work would be thrown away.
        if (!logger.isDebugEnabled()) return;

        logger.debug("-> {}({})", methodName(joinPoint), arguments(joinPoint));
    }

    @AfterReturning(pointcut = "serviceLayer()", returning = "result")
    public void logExit(JoinPoint joinPoint, Object result) {
        Logger logger = loggerFor(joinPoint);
        if (!logger.isDebugEnabled()) return;

        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        if (signature.getReturnType() == void.class) {
            logger.debug("<- {} done", methodName(joinPoint));
            return;
        }

        logger.debug("<- {} returned {}", methodName(joinPoint), LogSanitizer.result(result));
    }

    /**
     * Logged at WARN with the arguments, because the arguments are the whole
     * question when something fails. The stack trace is deliberately absent: it
     * belongs wherever the exception is finally handled, and printing it here as
     * well would put the same trace in the log twice for every failed request.
     */
    @AfterThrowing(pointcut = "serviceLayer()", throwing = "thrown")
    public void logFailure(JoinPoint joinPoint, Throwable thrown) {
        log.warn("!! {}({}) threw {}: {}",
                methodName(joinPoint),
                arguments(joinPoint),
                thrown.getClass().getSimpleName(),
                thrown.getMessage());
    }

    private String arguments(JoinPoint joinPoint) {
        Object[] values = joinPoint.getArgs();
        if (values.length == 0) return "";

        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        // Null unless the class was compiled with -parameters, which Spring Boot's
        // plugin turns on. The rendering degrades to positional if it is not.
        String[] names = signature.getParameterNames();

        StringJoiner joined = new StringJoiner(", ");
        for (int i = 0; i < values.length; i++) {
            String name = names == null || i >= names.length ? null : names[i];
            String rendered = LogSanitizer.argument(name, values[i]);

            joined.add(name == null ? rendered : name + "=" + rendered);
        }
        return joined.toString();
    }

    private String methodName(JoinPoint joinPoint) {
        return joinPoint.getSignature().getDeclaringType().getSimpleName()
                + "." + joinPoint.getSignature().getName();
    }

    private Logger loggerFor(JoinPoint joinPoint) {
        return LoggerFactory.getLogger(joinPoint.getSignature().getDeclaringType());
    }
}
