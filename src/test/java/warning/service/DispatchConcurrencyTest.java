package warning.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import warning.dao.DeliveryStatus;
import warning.dto.DispatchRequest;
import warning.dto.DispatchResult;
import warning.dto.FailurePage;
import warning.support.ControlledGateway;
import warning.support.InMemoryDeliveryDao;

/**
 * Threading behaviour of dispatch, driven by latches and a held gateway rather than sleeps.
 * Uses an in-memory DAO; the same guarantees are checked against MySQL in MySqlDispatchTest.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class DispatchConcurrencyTest {

    private static final long WAIT_SECONDS = 5;
    private static final long[] ALERT_101_PENDING = {1003, 1004, 1005, 1006, 1007, 1008, 1009, 1010};

    private final ExecutorService callers = Executors.newCachedThreadPool();
    private DeliveryService service;
    private ControlledGateway gateway;

    @AfterEach
    void tearDown() {
        if (gateway != null) {
            gateway.release();
        }
        if (service != null) {
            service.close();
        }
        callers.shutdownNow();
    }

    @ParameterizedTest(name = "worker limit {0}")
    @ValueSource(ints = {4, 2})
    void callsOverlapUpToTheLimitAndASecondDispatchIsBusy(int limit) throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, ALERT_101_PENDING);
        gateway = ControlledGateway.holdingAll();
        service = new DeliveryService(dao, gateway, limit);

        Future<DispatchResult> first = callers.submit(() -> service.dispatch(new DispatchRequest(101)));

        assertTrue(gateway.awaitEntered(limit, WAIT_SECONDS, TimeUnit.SECONDS), "calls should overlap");
        assertEquals(limit, gateway.inFlight());
        assertFalse(gateway.awaitEntered(1, 200, TimeUnit.MILLISECONDS), "no call beyond the limit may start");

        DispatchResult overlapping = clickAgain(101);
        assertEquals(DispatchResult.busy(101), overlapping);
        assertFalse(first.isDone(), "BUSY must be returned while the first run is still active");
        assertEquals(limit, gateway.totalCalls(), "BUSY must not call the gateway");

        gateway.release();
        assertEquals(DispatchResult.processed(101, 6, 2), first.get(WAIT_SECONDS, TimeUnit.SECONDS));

        assertEquals(limit, gateway.peak(), "peak overlap should equal the limit");
        Map<Long, Integer> calls = gateway.callsById();
        assertEquals(ALERT_101_PENDING.length, calls.size());
        for (long id : ALERT_101_PENDING) {
            assertEquals(1, calls.get(id), "delivery " + id + " must be sent exactly once");
        }

        assertEquals(DispatchResult.noWork(101), service.dispatch(new DispatchRequest(101)));
        assertEquals(ALERT_101_PENDING.length, gateway.totalCalls(), "NO_WORK must not call the gateway");
    }

    /** A second click whose answer must not depend on the active run; bounded, so a broken guard fails instead of hanging. */
    private DispatchResult clickAgain(long alertId) throws Exception {
        return callers.submit(() -> service.dispatch(new DispatchRequest(alertId))).get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void outcomesAreMappedFromTheGatewayAnswer() {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, ALERT_101_PENDING);
        gateway = ControlledGateway.open();
        service = new DeliveryService(dao, gateway);

        assertEquals(DispatchResult.processed(101, 6, 2), service.dispatch(new DispatchRequest(101)));

        assertEquals(DeliveryStatus.FAILED, dao.statusOf(1005));
        assertEquals("REJECTED", dao.errorCodeOf(1005));
        assertEquals(DeliveryStatus.FAILED, dao.statusOf(1007));
        assertEquals("IO_ERROR", dao.errorCodeOf(1007));
        assertEquals(DeliveryStatus.SENT, dao.statusOf(1003));
        assertNull(dao.errorCodeOf(1003));
    }

    @Test
    void aBatchWhereEveryDeliveryFailsIsStillProcessed() {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, 15, 25, 37);
        gateway = ControlledGateway.open();
        service = new DeliveryService(dao, gateway);

        assertEquals(DispatchResult.processed(101, 0, 3), service.dispatch(new DispatchRequest(101)));
    }

    @Test
    void anotherAlertUsesSpareCapacityWhileOneIsActive() throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, 1003, 1004).withAlert(102, 2002, 2003);
        gateway = ControlledGateway.holding(id -> id < 2000);
        service = new DeliveryService(dao, gateway, 4);

        Future<DispatchResult> first = callers.submit(() -> service.dispatch(new DispatchRequest(101)));
        assertTrue(gateway.awaitEntered(2, WAIT_SECONDS, TimeUnit.SECONDS));

        Future<DispatchResult> second = callers.submit(() -> service.dispatch(new DispatchRequest(102)));
        assertEquals(DispatchResult.processed(102, 2, 0), second.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertFalse(first.isDone(), "alert 101 is still held, yet alert 102 completed");

        gateway.release();
        assertEquals(DispatchResult.processed(101, 2, 0), first.get(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    @Test
    void theLimitIsSharedAcrossAlerts() throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao()
                .withAlert(101, 1003, 1004, 1006)
                .withAlert(102, 2002, 2003, 2004);
        gateway = ControlledGateway.holdingAll();
        service = new DeliveryService(dao, gateway, 2);

        Future<DispatchResult> first = callers.submit(() -> service.dispatch(new DispatchRequest(101)));
        Future<DispatchResult> second = callers.submit(() -> service.dispatch(new DispatchRequest(102)));

        assertTrue(gateway.awaitEntered(2, WAIT_SECONDS, TimeUnit.SECONDS));
        assertFalse(gateway.awaitEntered(1, 200, TimeUnit.MILLISECONDS), "two alerts must share the two workers");

        gateway.release();
        assertEquals(DispatchResult.processed(101, 3, 0), first.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(DispatchResult.processed(102, 3, 0), second.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(2, gateway.peak());
    }

    @Test
    void aFailedWriteReachesTheCallerOnlyAfterEveryTaskFinished() throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, ALERT_101_PENDING);
        dao.failWritesFor(1004);
        gateway = ControlledGateway.holding(id -> id != 1004);
        service = new DeliveryService(dao, gateway, 4);

        Future<DispatchResult> first = callers.submit(() -> service.dispatch(new DispatchRequest(101)));

        // 1004 fails at once and frees its worker; the other calls are held open.
        assertTrue(gateway.awaitEntered(5, WAIT_SECONDS, TimeUnit.SECONDS));
        assertFalse(first.isDone(), "the failure must not be reported while other tasks are running");
        assertEquals(DispatchResult.busy(101), clickAgain(101),
                "the guard stays held after a worker failure");

        gateway.release();
        ExecutionException thrown = assertThrows(ExecutionException.class,
                () -> first.get(WAIT_SECONDS, TimeUnit.SECONDS));
        DispatchFailedException failure = assertInstanceOf(DispatchFailedException.class, thrown.getCause());
        assertInstanceOf(DataAccessException.class, failure.getCause());
        assertEquals(5, failure.sent());
        assertEquals(2, failure.failed());

        // Completed writes are preserved, the failed row is still PENDING and the guard is free again.
        assertEquals(DeliveryStatus.SENT, dao.statusOf(1003));
        assertEquals(DeliveryStatus.FAILED, dao.statusOf(1005));
        assertEquals(DeliveryStatus.PENDING, dao.statusOf(1004));
        dao.clearWriteFailures();
        assertEquals(DispatchResult.processed(101, 1, 0), service.dispatch(new DispatchRequest(101)));
        assertEquals(2, gateway.callsById().get(1004L), "only the unrecorded delivery is sent again, by a new call");
    }

    @Test
    void anUnexpectedGatewayFailureReachesTheCallerAndLeavesTheRowPending() {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, 1003, 1004);
        service = new DeliveryService(dao, (id, channel, destination, message) -> {
            if (id == 1004) {
                throw new IllegalStateException("gateway bug");
            }
            return true;
        });

        DispatchFailedException failure = assertThrows(DispatchFailedException.class,
                () -> service.dispatch(new DispatchRequest(101)));
        assertInstanceOf(IllegalStateException.class, failure.getCause());
        assertEquals(DeliveryStatus.SENT, dao.statusOf(1003));
        assertEquals(DeliveryStatus.PENDING, dao.statusOf(1004));
    }

    @Test
    void interruptingTheCallerDoesNotAbandonTheBatch() throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, ALERT_101_PENDING);
        gateway = ControlledGateway.holdingAll();
        service = new DeliveryService(dao, gateway, 4);

        AtomicReference<DispatchResult> result = new AtomicReference<>();
        AtomicBoolean interruptFlagRestored = new AtomicBoolean();
        Thread caller = new Thread(() -> {
            result.set(service.dispatch(new DispatchRequest(101)));
            interruptFlagRestored.set(Thread.currentThread().isInterrupted());
        }, "dispatch-caller");
        caller.start();
        assertTrue(gateway.awaitEntered(4, WAIT_SECONDS, TimeUnit.SECONDS));

        caller.interrupt();
        caller.join(200);
        assertTrue(caller.isAlive(), "dispatch keeps waiting for its workers after an interrupt");
        assertEquals(DispatchResult.busy(101), clickAgain(101));

        gateway.release();
        caller.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        assertFalse(caller.isAlive());
        assertEquals(DispatchResult.processed(101, 6, 2), result.get());
        assertTrue(interruptFlagRestored.get(), "the interrupt is handed back to the caller");
        assertEquals(8, gateway.totalCalls());
    }

    @Test
    void closeWaitsForTheActiveRunAndThenRejectsNewWork() throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, ALERT_101_PENDING);
        gateway = ControlledGateway.holdingAll();
        service = new DeliveryService(dao, gateway, 4);

        Future<DispatchResult> first = callers.submit(() -> service.dispatch(new DispatchRequest(101)));
        assertTrue(gateway.awaitEntered(4, WAIT_SECONDS, TimeUnit.SECONDS));

        CompletableFuture<Void> closing = CompletableFuture.runAsync(service::close, callers);
        assertThrows(java.util.concurrent.TimeoutException.class, () -> closing.get(200, TimeUnit.MILLISECONDS),
                "close waits while deliveries are in flight");

        gateway.release();
        closing.get(WAIT_SECONDS, TimeUnit.SECONDS);
        assertEquals(DispatchResult.processed(101, 6, 2), first.get(WAIT_SECONDS, TimeUnit.SECONDS));

        assertThrows(ServiceClosedException.class, () -> service.dispatch(new DispatchRequest(101)));
        assertThrows(ServiceClosedException.class, () -> service.summary(101));
        service.close(); // idempotent
    }

    @Test
    void closeInterruptsWorkersThatOutliveTheShutdownTimeout() throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, ALERT_101_PENDING);
        gateway = ControlledGateway.holdingAll();
        service = new DeliveryService(dao, gateway, 2, Duration.ofMillis(100));

        Future<DispatchResult> first = callers.submit(() -> service.dispatch(new DispatchRequest(101)));
        assertTrue(gateway.awaitEntered(2, WAIT_SECONDS, TimeUnit.SECONDS));

        service.close();

        ExecutionException thrown = assertThrows(ExecutionException.class,
                () -> first.get(WAIT_SECONDS, TimeUnit.SECONDS), "the waiting dispatch is released, not hung");
        assertInstanceOf(DispatchFailedException.class, thrown.getCause());
        assertEquals(2, gateway.totalCalls(), "queued deliveries were cancelled before reaching the gateway");
        for (long id : ALERT_101_PENDING) {
            assertEquals(DeliveryStatus.PENDING, dao.statusOf(id), "an interrupted call is not a delivery failure");
        }
    }

    @Test
    void invalidInputIsRejectedBeforeAnyQuery() {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, ALERT_101_PENDING);
        service = new DeliveryService(dao, ControlledGateway.open());

        assertThrows(IllegalArgumentException.class, () -> service.dispatch(new DispatchRequest(0)));
        assertThrows(IllegalArgumentException.class, () -> service.summary(0));
        assertThrows(IllegalArgumentException.class, () -> service.summary(-7));
        assertThrows(IllegalArgumentException.class, () -> service.failures(new FailurePage(101, 51, 0)));
        assertThrows(IllegalArgumentException.class, () -> service.failures(new FailurePage(101, 10, -1)));
        assertThrows(NullPointerException.class, () -> service.dispatch(null));
        assertThrows(NullPointerException.class, () -> service.failures(null));
        assertEquals(0, dao.calls(), "validation must happen before the DAO is touched");
    }

    @Test
    void unknownAndEmptyAlertsAreDifferent() {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(103);
        gateway = ControlledGateway.open();
        service = new DeliveryService(dao, gateway);

        assertEquals(DispatchResult.noWork(103), service.dispatch(new DispatchRequest(103)));
        assertEquals(List.of(), service.summary(103));
        assertEquals(List.of(), service.failures(new FailurePage(103, 10, 0)));

        assertEquals(999, assertThrows(AlertNotFoundException.class,
                () -> service.dispatch(new DispatchRequest(999))).alertId());
        assertThrows(AlertNotFoundException.class, () -> service.summary(999));
        assertThrows(AlertNotFoundException.class, () -> service.failures(new FailurePage(999, 10, 0)));
        assertEquals(0, gateway.totalCalls());
    }
}
