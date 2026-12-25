package warning.service;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import warning.dao.DeliveryDao;
import warning.dao.DeliveryOutcome;
import warning.dao.PendingDelivery;
import warning.dto.AlertIds;
import warning.dto.ChannelSummary;
import warning.dto.DispatchRequest;
import warning.dto.DispatchResult;
import warning.dto.FailedDelivery;
import warning.dto.FailurePage;
import warning.gateway.DeliveryGateway;

/**
 * Dispatches pending deliveries in parallel and answers the two reporting queries.
 * One instance is shared by all callers: a fixed worker pool bounds gateway calls across
 * every alert, and a per-alert guard makes an overlapping dispatch return BUSY.
 */
public final class DeliveryService implements DeliveryOperations, AutoCloseable {

    public static final int DEFAULT_MAX_CONCURRENT_CALLS = 4;
    public static final Duration DEFAULT_SHUTDOWN_TIMEOUT = Duration.ofSeconds(30);

    private final DeliveryDao dao;
    private final DeliveryGateway gateway;
    private final ExecutorService workers;
    private final Duration shutdownTimeout;
    private final Set<Long> activeAlerts = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean();

    public DeliveryService(DeliveryDao dao, DeliveryGateway gateway) {
        this(dao, gateway, DEFAULT_MAX_CONCURRENT_CALLS, DEFAULT_SHUTDOWN_TIMEOUT);
    }

    public DeliveryService(DeliveryDao dao, DeliveryGateway gateway, int maxConcurrentCalls) {
        this(dao, gateway, maxConcurrentCalls, DEFAULT_SHUTDOWN_TIMEOUT);
    }

    public DeliveryService(DeliveryDao dao, DeliveryGateway gateway, int maxConcurrentCalls,
                           Duration shutdownTimeout) {
        this.dao = Objects.requireNonNull(dao, "dao");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.shutdownTimeout = Objects.requireNonNull(shutdownTimeout, "shutdownTimeout");
        if (maxConcurrentCalls < 1) {
            throw new IllegalArgumentException("maxConcurrentCalls must be at least 1, got " + maxConcurrentCalls);
        }
        this.workers = Executors.newFixedThreadPool(maxConcurrentCalls, new WorkerThreadFactory());
    }

    /**
     * Sends every pending delivery of the alert once and returns this call's counts.
     * Returns BUSY at once if the alert is already being dispatched and NO_WORK if nothing is pending.
     * The guard is held until every submitted task has finished, also when one of them fails.
     */
    @Override
    public DispatchResult dispatch(DispatchRequest request) {
        Objects.requireNonNull(request, "request");
        ensureOpen();
        long alertId = request.alertId();
        requireExistingAlert(alertId);
        if (!activeAlerts.add(alertId)) {
            return DispatchResult.busy(alertId);
        }
        try {
            List<PendingDelivery> pending = dao.findPending(alertId);
            if (pending.isEmpty()) {
                return DispatchResult.noWork(alertId);
            }
            return runBatch(alertId, pending);
        } finally {
            activeAlerts.remove(alertId);
        }
    }

    /** Stored counts per channel for one alert; empty for an alert without deliveries. */
    @Override
    public List<ChannelSummary> summary(long alertId) {
        AlertIds.requirePositive(alertId);
        ensureOpen();
        requireExistingAlert(alertId);
        return dao.summariseByChannel(alertId);
    }

    /** One page of the alert's failed deliveries, ordered by delivery ID. */
    @Override
    public List<FailedDelivery> failures(FailurePage request) {
        Objects.requireNonNull(request, "request");
        ensureOpen();
        requireExistingAlert(request.alertId());
        return dao.findFailures(request.alertId(), request.limit(), request.offset());
    }

    /**
     * Stops accepting work and lets running and queued deliveries finish. If they do not finish
     * within the shutdown timeout, running workers are interrupted and queued ones cancelled.
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        workers.shutdown();
        try {
            if (!workers.awaitTermination(shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                cancelQueued(workers.shutdownNow());
            }
        } catch (InterruptedException e) {
            cancelQueued(workers.shutdownNow());
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Submits one task per delivery, then waits for all of them before returning or throwing.
     * A caller interrupt does not cancel the batch: the wait continues and the flag is restored.
     */
    private DispatchResult runBatch(long alertId, List<PendingDelivery> pending) {
        List<Future<Boolean>> submitted = new ArrayList<>(pending.size());
        Throwable failure = null;
        try {
            for (PendingDelivery delivery : pending) {
                submitted.add(workers.submit(() -> attempt(delivery)));
            }
        } catch (RejectedExecutionException e) {
            failure = e; // the service was closed mid-submission; still wait for what was accepted
        }

        int sent = 0;
        int failed = 0;
        boolean interrupted = false;
        for (Future<Boolean> task : submitted) {
            boolean finished = false;
            while (!finished) {
                try {
                    if (task.get()) {
                        sent++;
                    } else {
                        failed++;
                    }
                    finished = true;
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException e) {
                    failure = combine(failure, e.getCause());
                    finished = true;
                } catch (CancellationException e) {
                    failure = combine(failure, e);
                    finished = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (failure != null) {
            throw new DispatchFailedException(alertId, sent, failed, failure);
        }
        return DispatchResult.processed(alertId, sent, failed);
    }

    /**
     * Calls the gateway once with no connection held, then records the outcome.
     * Returns true for SENT and false for FAILED; anything unexpected propagates and leaves the row PENDING.
     */
    private boolean attempt(PendingDelivery delivery) throws InterruptedIOException {
        DeliveryOutcome outcome;
        try {
            boolean accepted = gateway.send(delivery.deliveryId(), delivery.channel().name(),
                    delivery.destination(), delivery.message());
            outcome = accepted ? DeliveryOutcome.SENT : DeliveryOutcome.REJECTED;
        } catch (InterruptedIOException e) {
            throw e; // a cancelled call, not a delivery failure
        } catch (IOException e) {
            outcome = DeliveryOutcome.IO_ERROR;
        }
        dao.recordOutcome(delivery.deliveryId(), outcome);
        return outcome.isSent();
    }

    private void requireExistingAlert(long alertId) {
        if (!dao.alertExists(alertId)) {
            throw new AlertNotFoundException(alertId);
        }
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new ServiceClosedException();
        }
    }

    /** Cancels tasks that never started so that dispatch callers waiting on them are released. */
    private static void cancelQueued(List<Runnable> neverStarted) {
        for (Runnable task : neverStarted) {
            if (task instanceof Future<?> future) {
                future.cancel(false);
            }
        }
    }

    private static Throwable combine(Throwable first, Throwable next) {
        if (first == null) {
            return next;
        }
        if (first != next) {
            first.addSuppressed(next);
        }
        return first;
    }

    private static final class WorkerThreadFactory implements ThreadFactory {

        private final AtomicInteger sequence = new AtomicInteger();

        @Override
        public Thread newThread(Runnable task) {
            Thread thread = new Thread(task, "delivery-worker-" + sequence.incrementAndGet());
            thread.setDaemon(false);
            return thread;
        }
    }
}
