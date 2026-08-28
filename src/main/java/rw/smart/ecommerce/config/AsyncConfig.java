package rw.smart.ecommerce.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.Arrays;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Every thread pool in the application, in one place.
 *
 * <h2>Why three pools rather than one</h2>
 *
 * A single shared executor lets the slowest task class dictate the queueing
 * behaviour of every other one, and — more importantly — forces one rejection
 * policy onto tasks that deserve different ones. Dropping a log line when the
 * queue fills is correct. Dropping an audit record is not. The policy is the
 * reason these are separate beans, not the thread count.
 *
 * <h2>How these are sized</h2>
 *
 * Not by {@code availableProcessors()}, and not by the I/O formula
 * {@code threads = cores × (1 + wait/compute)}. That formula on a twelve-core
 * workstation suggests roughly forty-eight threads, and it is the wrong answer
 * twice over: it sizes to the machine the developer happens to have rather than
 * the two-vCPU container the same jar runs on, and it assumes CPU is the scarce
 * resource when in this application the scarce resource is the JDBC connection
 * pool.
 *
 * So the pools are sized against the <b>connection budget</b> instead:
 *
 * <ul>
 *   <li>{@link #EVENT_EXECUTOR} contributes <b>zero</b> connections. Its
 *       listeners are forbidden from touching PostgreSQL — notification is a
 *       dispatch, the audit trail is MongoDB (a separate driver pool) and
 *       analytics is in-heap. That constraint is what lets this pool grow under
 *       a checkout burst without starving the requests it is speeding up.</li>
 *   <li>{@link #REPORT_EXECUTOR} is the only background consumer of Hikari. Its
 *       maximum of eight threads is the hard ceiling on concurrent report
 *       connections, whatever the number of dashboard requests in flight,
 *       leaving at least twelve of the production pool's twenty for Tomcat.</li>
 *   <li>{@link #ACCESS_LOG_EXECUTOR} writes to MongoDB only. Also zero.</li>
 * </ul>
 *
 * Every size is externalised so a deployment can raise it without a rebuild.
 *
 * <h2>Bounded queues, on purpose</h2>
 *
 * {@code ThreadPoolTaskExecutor} defaults its queue capacity to
 * {@code Integer.MAX_VALUE}. With an unbounded queue a pool never grows past its
 * core size, because the queue never fills and there is nothing to trigger the
 * expansion — {@code maxPoolSize} becomes dead configuration and the rejection
 * policy is never reached. Every pool here therefore declares a finite capacity.
 */
@Slf4j
@Configuration
@EnableAsync
public class AsyncConfig implements AsyncConfigurer {

    public static final String ACCESS_LOG_EXECUTOR = "accessLogExecutor";
    public static final String EVENT_EXECUTOR = "eventExecutor";
    public static final String REPORT_EXECUTOR = "reportExecutor";

    /**
     * Executor for access-log writes.
     *
     * The monitoring aspect runs on every service call, and its MongoDB insert was
     * costing each request a network round trip it did not need to wait for. Moving
     * the write off the request thread is the single largest latency win available
     * in the monitoring path.
     *
     * The queue is bounded and the rejection policy discards. That combination is
     * chosen on purpose: if logging cannot keep up, the correct outcome is to lose
     * log lines, not to slow down or fail the orders that produced them.
     */
    @Bean(name = ACCESS_LOG_EXECUTOR)
    public Executor accessLogExecutor(
            @Value("${app.async.access-log.core-size:2}") int coreSize,
            @Value("${app.async.access-log.max-size:4}") int maxSize,
            @Value("${app.async.access-log.queue-capacity:500}") int queueCapacity) {

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(coreSize);
        executor.setMaxPoolSize(maxSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("access-log-");
        executor.setRejectedExecutionHandler((task, runner) ->
                log.warn("Access-log queue is full; dropping one entry"));
        // Do not hold shutdown open waiting for log writes to drain.
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.initialize();
        return executor;
    }

    /**
     * Executor for the order side effects published at {@code AFTER_COMMIT}:
     * confirmation, audit, analytics.
     *
     * <h4>Why {@code CallerRunsPolicy} here and discard for the log pool</h4>
     *
     * These tasks are not observations of the system, they are part of what the
     * business considers to have happened. Silently dropping an audit record when
     * a queue fills would mean the compliance trail is complete exactly when
     * nothing interesting is going on and full of holes during the traffic spike
     * anyone would want to audit.
     *
     * {@code CallerRunsPolicy} applies back-pressure instead: when the queue is
     * full the submitting thread executes the task itself, which slows the rate
     * of new submissions and lets the pool drain. The cost is worth naming
     * precisely — because these listeners fire after the transaction has already
     * committed, a caller running a task inline lengthens one response but holds
     * no database lock and puts no order at risk.
     *
     * <h4>Queue capacity 1 000</h4>
     *
     * Checkout traffic is bursty by nature. At a few milliseconds per side
     * effect, a thousand buffered tasks drain in well under a minute, so the
     * queue absorbs a flash sale without ever reaching the rejection handler —
     * while still being small enough that a genuinely wedged pool produces
     * back-pressure rather than an {@code OutOfMemoryError}.
     *
     * <h4>Draining on shutdown</h4>
     *
     * Unlike the log pool, this one waits. An audit record already accepted
     * should be written before the JVM exits; the bound keeps a hung MongoDB
     * from turning a restart into a hang.
     */
    @Bean(name = EVENT_EXECUTOR)
    public Executor eventExecutor(
            @Value("${app.async.event.core-size:4}") int coreSize,
            @Value("${app.async.event.max-size:8}") int maxSize,
            @Value("${app.async.event.queue-capacity:1000}") int queueCapacity,
            @Value("${app.async.event.shutdown-await-seconds:20}") int awaitSeconds) {

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(coreSize);
        executor.setMaxPoolSize(maxSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("event-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(awaitSeconds);
        executor.initialize();

        log.info("Event executor ready: core={}, max={}, queue={}", coreSize, maxSize, queueCapacity);
        return executor;
    }

    /**
     * Executor for the parallel report fan-out.
     *
     * <h4>Why a dedicated pool instead of {@code ForkJoinPool.commonPool()}</h4>
     *
     * {@code CompletableFuture.supplyAsync} without an executor uses the common
     * pool, which is sized {@code availableProcessors() - 1}, is shared by every
     * parallel stream in the JVM, and is built for non-blocking CPU work.
     * Parking a handful of threads there on blocking JDBC calls starves every
     * other parallel operation in the process, including any in the same
     * request. A named pool also makes the connection arithmetic in the class
     * notes possible at all — there is no way to bound the common pool's
     * appetite for connections.
     *
     * <h4>Queue capacity 50, an order of magnitude below the event queue</h4>
     *
     * A report task is only worth running while its HTTP request is still
     * waiting. A deep queue here would faithfully execute work whose callers
     * timed out minutes ago; a shallow one plus {@code CallerRunsPolicy}
     * degrades a dashboard request to serial execution, which is slower but
     * still correct and still answers.
     */
    @Bean(name = REPORT_EXECUTOR)
    public Executor reportExecutor(
            @Value("${app.async.report.core-size:4}") int coreSize,
            @Value("${app.async.report.max-size:8}") int maxSize,
            @Value("${app.async.report.queue-capacity:50}") int queueCapacity) {

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(coreSize);
        executor.setMaxPoolSize(maxSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("report-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        // A report nobody is waiting for any more is not worth delaying shutdown.
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.initialize();

        log.info("Report executor ready: core={}, max={}, queue={}", coreSize, maxSize, queueCapacity);
        return executor;
    }

    /**
     * The backstop for exceptions thrown by {@code void} {@code @Async} methods.
     *
     * There is nowhere for such an exception to propagate: the request that
     * triggered the work returned long ago, and without a handler Spring logs it
     * at a level and in a format nobody is watching. Each listener catches its
     * own failures — see the listener classes — so reaching this handler means a
     * listener has a bug rather than a dependency having a bad day, and it is
     * logged as an error with the method that produced it.
     *
     * Methods returning {@code CompletableFuture} never arrive here; their
     * exception is delivered through the future, which is why the report fan-out
     * handles failure at the join instead.
     */
    @Override
    public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
        return (throwable, method, params) -> log.error(
                "Unhandled exception in async method {}.{}({})",
                method.getDeclaringClass().getSimpleName(),
                method.getName(),
                Arrays.toString(params),
                throwable);
    }

    /**
     * Deliberately null, which leaves {@code @Async} with no default executor.
     *
     * Spring falls back to a {@code SimpleAsyncTaskExecutor} when no default is
     * configured, and that class starts a brand new thread per invocation with no
     * pool and no bound — the opposite of everything above. Returning null here
     * does not reintroduce it: the fallback only applies to an {@code @Async}
     * with no qualifier, and every {@code @Async} in this codebase names the
     * executor it wants. Naming a default would make an un-qualified
     * {@code @Async} silently work, and silently work is how a task ends up on
     * the wrong pool.
     */
    @Override
    public Executor getAsyncExecutor() {
        return null;
    }
}
