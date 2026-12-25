package warning.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import warning.dao.DeliveryDao;
import warning.dao.DeliveryOutcome;
import warning.dao.DeliveryStatus;
import warning.dao.PendingDelivery;
import warning.dto.ChannelSummary;
import warning.dto.DispatchOutcome;
import warning.dto.DispatchRequest;
import warning.dto.DispatchResult;
import warning.dto.FailedDelivery;
import warning.support.ControlledGateway;
import warning.support.InMemoryDeliveryDao;

/**
 * Callers that collide at the same instant, and a second click at each stage of a run: while the
 * rows are loading, while a call is open and while a result is being written. DispatchConcurrencyTest
 * covers the limit, failures, interruption and shutdown of a single run.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class DispatchRaceTest {

    private static final long WAIT_SECONDS = 5;
    private static final long[] ALERT_101_PENDING = {1003, 1004, 1005, 1006, 1007, 1008, 1009, 1010};

    private final ExecutorService callers = Executors.newCachedThreadPool();
    private DeliveryService service;
    private ControlledGateway gateway = ControlledGateway.open();

    @AfterEach
    void tearDown() {
        gateway.release();
        if (service != null) {
            service.close();
        }
        callers.shutdownNow();
    }

    @RepeatedTest(20)
    void ofManySimultaneousClicksExactlyOneRunsAndTheRestAreBusy() throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, ALERT_101_PENDING);
        gateway = ControlledGateway.holdingAll();
        service = new DeliveryService(dao, gateway, 4);

        // The winner cannot finish while its calls are held, so every other click must be BUSY.
        List<Future<DispatchResult>> clicks = startTogether(32, click -> 101L);
        int busy = 0;
        Future<DispatchResult> winner = null;
        assertTrue(gateway.awaitEntered(4, WAIT_SECONDS, TimeUnit.SECONDS));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (busy < 31) {
            assertTrue(System.nanoTime() < deadline, "only " + busy + " of 31 clicks were answered BUSY");
            busy = 0;
            for (Future<DispatchResult> click : clicks) {
                if (click.isDone()) {
                    assertEquals(DispatchResult.busy(101), click.get());
                    busy++;
                } else {
                    winner = click;
                }
            }
            Thread.onSpinWait();
        }

        gateway.release();
        assertEquals(DispatchResult.processed(101, 6, 2), winner.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertEachSentOnce(ALERT_101_PENDING);
    }

    @RepeatedTest(50)
    void clicksRacingAFastRunNeverSendADeliveryTwice() throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, ALERT_101_PENDING);
        service = new DeliveryService(dao, gateway, 4);

        // Nothing is held, so clicks land before, during and just after the run.
        int processed = 0;
        for (Future<DispatchResult> click : startTogether(16, click -> 101L)) {
            DispatchResult result = click.get(WAIT_SECONDS, TimeUnit.SECONDS);
            if (result.outcome() == DispatchOutcome.PROCESSED) {
                assertEquals(DispatchResult.processed(101, 6, 2), result);
                processed++;
            }
        }
        assertEquals(1, processed, "one click does all the work; the others are BUSY or NO_WORK");
        assertEachSentOnce(ALERT_101_PENDING);
    }

    @RepeatedTest(10)
    void manyAlertsClickedTwiceAtOnceStaySeparateAndWithinTheLimit() throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao();
        int alerts = 10;
        for (int alert = 1; alert <= alerts; alert++) {
            dao.withAlert(alert, alert * 100 + 1, alert * 100 + 2, alert * 100 + 3, alert * 100 + 5);
        }
        service = new DeliveryService(dao, gateway, 3);

        int[] processed = new int[alerts + 1];
        for (Future<DispatchResult> click : startTogether(alerts * 2, click -> click % alerts + 1L)) {
            DispatchResult result = click.get(WAIT_SECONDS, TimeUnit.SECONDS);
            if (result.outcome() == DispatchOutcome.PROCESSED) {
                assertEquals(DispatchResult.processed(result.alertId(), 3, 1), result);
                processed[(int) result.alertId()]++;
            }
        }
        for (int alert = 1; alert <= alerts; alert++) {
            assertEquals(1, processed[alert], "alert " + alert);
            assertEachSentOnce(alert * 100 + 1, alert * 100 + 2, alert * 100 + 3, alert * 100 + 5);
        }
        assertTrue(gateway.peak() <= 3, "peak was " + gateway.peak());
    }

    @Test
    void aClickWhileTheRowsAreStillLoadingIsBusy() throws Exception {
        CountDownLatch loading = new CountDownLatch(1);
        CountDownLatch mayLoad = new CountDownLatch(1);
        InMemoryDeliveryDao store = new InMemoryDeliveryDao().withAlert(101, ALERT_101_PENDING);
        service = new DeliveryService(new DelegatingDao(store) {
            @Override
            public List<PendingDelivery> findPending(long alertId) {
                loading.countDown();
                await(mayLoad);
                return super.findPending(alertId);
            }
        }, gateway);

        Future<DispatchResult> first = dispatchInBackground(101);
        assertTrue(loading.await(WAIT_SECONDS, TimeUnit.SECONDS));
        // If rows were loaded before the guard was taken, this click would load them as well.
        Future<DispatchResult> second = dispatchInBackground(101);
        try {
            assertEquals(DispatchResult.busy(101), second.get(1, TimeUnit.SECONDS));
        } finally {
            mayLoad.countDown();
        }
        assertEquals(DispatchResult.processed(101, 6, 2), first.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertEachSentOnce(ALERT_101_PENDING);
    }

    @Test
    void aClickWhileAResultIsStillBeingWrittenIsBusy() throws Exception {
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch mayWrite = new CountDownLatch(1);
        InMemoryDeliveryDao store = new InMemoryDeliveryDao().withAlert(101, ALERT_101_PENDING);
        service = new DeliveryService(new DelegatingDao(store) {
            @Override
            public void recordOutcome(long deliveryId, DeliveryOutcome outcome) {
                if (deliveryId == 1003) {
                    writing.countDown();
                    await(mayWrite);
                }
                super.recordOutcome(deliveryId, outcome);
            }
        }, gateway);

        Future<DispatchResult> first = dispatchInBackground(101);
        try {
            assertTrue(gateway.awaitEntered(8, WAIT_SECONDS, TimeUnit.SECONDS), "every call was made");
            assertTrue(writing.await(WAIT_SECONDS, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> first.get(200, TimeUnit.MILLISECONDS),
                    "dispatch waits for writes, not only for gateway calls");
            assertEquals(DispatchResult.busy(101),
                    dispatchInBackground(101).get(WAIT_SECONDS, TimeUnit.SECONDS));
        } finally {
            mayWrite.countDown();
        }
        assertEquals(DispatchResult.processed(101, 6, 2), first.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertEachSentOnce(ALERT_101_PENDING);
    }

    @Test
    void aFailedLoadReleasesTheGuard() {
        AtomicBoolean down = new AtomicBoolean(true);
        InMemoryDeliveryDao store = new InMemoryDeliveryDao().withAlert(101, ALERT_101_PENDING);
        service = new DeliveryService(new DelegatingDao(store) {
            @Override
            public List<PendingDelivery> findPending(long alertId) {
                if (down.get()) {
                    throw new DataAccessResourceFailureException("database down");
                }
                return super.findPending(alertId);
            }
        }, gateway);

        assertThrows(DataAccessException.class, () -> service.dispatch(new DispatchRequest(101)));
        assertEquals(0, gateway.totalCalls());

        down.set(false);
        assertEquals(DispatchResult.processed(101, 6, 2), service.dispatch(new DispatchRequest(101)),
                "the alert must not stay BUSY after a failed load");
    }

    @Test
    void workersThatFailTogetherAreAllReported() {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, 1001, 1002, 1003, 1004);
        CyclicBarrier allFourInside = new CyclicBarrier(4);
        service = new DeliveryService(dao, (id, channel, destination, message) -> {
            try {
                allFourInside.await(WAIT_SECONDS, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new AssertionError("the four calls did not overlap", e);
            }
            throw new IllegalStateException("bug " + id);
        }, 4);

        DispatchFailedException failure = assertThrows(DispatchFailedException.class,
                () -> service.dispatch(new DispatchRequest(101)));
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertEquals(3, failure.getCause().getSuppressed().length, "the other three failures are attached");
        assertEquals(0, failure.sent() + failure.failed());
    }

    @Test
    void aCallerInterruptedBeforehandStillCompletesTheBatchAndKeepsItsFlag() throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, ALERT_101_PENDING);
        service = new DeliveryService(dao, gateway, 4);

        Future<Boolean> flagKept = callers.submit(() -> {
            Thread.currentThread().interrupt();
            assertEquals(DispatchResult.processed(101, 6, 2), service.dispatch(new DispatchRequest(101)));
            return Thread.interrupted();
        });
        assertTrue(flagKept.get(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    @RepeatedTest(20)
    void closingDuringARushLosesAndRepeatsNothing() throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao();
        List<Long> ids = new ArrayList<>();
        for (int alert = 1; alert <= 8; alert++) {
            for (int n = 0; n < 5; n++) {
                long id = alert * 100L + n;
                dao.withAlert(alert, id);
                ids.add(id);
            }
        }
        service = new DeliveryService(dao, gateway, 4);

        List<Future<DispatchResult>> clicks = startTogether(8, click -> click + 1L);
        service.close();

        for (Future<DispatchResult> click : clicks) {
            try {
                assertEquals(DispatchOutcome.PROCESSED, click.get(WAIT_SECONDS, TimeUnit.SECONDS).outcome());
            } catch (ExecutionException e) {
                assertTrue(e.getCause() instanceof ServiceClosedException
                        || e.getCause() instanceof DispatchFailedException, "unexpected " + e.getCause());
            }
        }
        for (long id : ids) {
            int calls = gateway.callsById().getOrDefault(id, 0);
            assertTrue(calls <= 1, "delivery " + id + " was sent " + calls + " times");
            assertEquals(calls == 1 ? DeliveryStatus.SENT : DeliveryStatus.PENDING, dao.statusOf(id),
                    "delivery " + id + " must be recorded exactly when it was sent");
        }
    }

    @Test
    void workerThreadsAreReusedAndEndWithTheService() throws Exception {
        long[] ids = new long[40];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = 2000 + i;
        }
        Set<Thread> threads = ConcurrentHashMap.newKeySet();
        service = new DeliveryService(new InMemoryDeliveryDao().withAlert(101, ids),
                (id, channel, destination, message) -> {
                    threads.add(Thread.currentThread());
                    return true;
                }, 4);

        assertEquals(DispatchResult.processed(101, 40, 0), service.dispatch(new DispatchRequest(101)));
        assertEquals(4, threads.size(), "40 deliveries run on 4 threads");
        assertFalse(threads.contains(Thread.currentThread()), "never on the caller's thread");

        service.close();
        for (Thread thread : threads) {
            thread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
            assertFalse(thread.isAlive(), thread.getName() + " outlived the service");
        }
    }

    private interface AlertForClick {
        long alertId(int click);
    }

    /** Starts one dispatch per click, all released by the same barrier so that they collide. */
    private List<Future<DispatchResult>> startTogether(int clicks, AlertForClick alerts) throws Exception {
        CyclicBarrier start = new CyclicBarrier(clicks + 1);
        List<Future<DispatchResult>> started = new ArrayList<>();
        for (int i = 0; i < clicks; i++) {
            long alertId = alerts.alertId(i);
            Callable<DispatchResult> click = () -> {
                start.await(WAIT_SECONDS, TimeUnit.SECONDS);
                return service.dispatch(new DispatchRequest(alertId));
            };
            started.add(callers.submit(click));
        }
        start.await(WAIT_SECONDS, TimeUnit.SECONDS);
        return started;
    }

    private Future<DispatchResult> dispatchInBackground(long alertId) {
        return callers.submit(() -> service.dispatch(new DispatchRequest(alertId)));
    }

    private void assertEachSentOnce(long... ids) {
        for (long id : ids) {
            assertEquals(1, gateway.callsById().get(id), "delivery " + id + " must be sent exactly once");
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(WAIT_SECONDS, TimeUnit.SECONDS), "the test never released the DAO");
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Passes everything through; tests override the one call they want to hold or break. */
    private static class DelegatingDao implements DeliveryDao {

        private final DeliveryDao delegate;

        DelegatingDao(DeliveryDao delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean alertExists(long alertId) {
            return delegate.alertExists(alertId);
        }

        @Override
        public List<PendingDelivery> findPending(long alertId) {
            return delegate.findPending(alertId);
        }

        @Override
        public void recordOutcome(long deliveryId, DeliveryOutcome outcome) {
            delegate.recordOutcome(deliveryId, outcome);
        }

        @Override
        public List<ChannelSummary> summariseByChannel(long alertId) {
            return delegate.summariseByChannel(alertId);
        }

        @Override
        public List<FailedDelivery> findFailures(long alertId, int limit, int offset) {
            return delegate.findFailures(alertId, limit, offset);
        }
    }
}
