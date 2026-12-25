package warning.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import warning.dto.DispatchOutcome;
import warning.dto.DispatchRequest;
import warning.dto.DispatchResult;
import warning.support.ControlledGateway;
import warning.support.InMemoryDeliveryDao;

/** The dispatch rules under a large batch, many callers and a long series of runs. */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class DispatchLoadTest {

    private static final long WAIT_SECONDS = 30;

    private final ExecutorService callers = Executors.newCachedThreadPool();
    private DeliveryService service;

    @AfterEach
    void tearDown() {
        service.close();
        callers.shutdownNow();
    }

    @Test
    void aLargeBatchClickedByManyCallersIsSentOnce() throws Exception {
        // IDs 10000 to 14999: one in ten ends in 5 and one in ten ends in 7.
        long[] ids = LongStream.range(10_000, 15_000).toArray();
        ControlledGateway gateway = ControlledGateway.open();
        service = new DeliveryService(new InMemoryDeliveryDao().withAlert(101, ids), gateway, 4);

        int clicks = 200;
        CyclicBarrier start = new CyclicBarrier(clicks);
        List<Future<DispatchResult>> results = new ArrayList<>();
        for (int i = 0; i < clicks; i++) {
            results.add(callers.submit(() -> {
                start.await(WAIT_SECONDS, TimeUnit.SECONDS);
                return service.dispatch(new DispatchRequest(101));
            }));
        }
        List<DispatchResult> processed = new ArrayList<>();
        for (Future<DispatchResult> result : results) {
            DispatchResult answer = result.get(WAIT_SECONDS, TimeUnit.SECONDS);
            if (answer.outcome() == DispatchOutcome.PROCESSED) {
                processed.add(answer);
            }
        }

        assertEquals(List.of(DispatchResult.processed(101, 4_000, 1_000)), processed);
        assertEquals(5_000, gateway.callsById().size());
        assertEquals(5_000, gateway.totalCalls(), "every delivery is sent exactly once");
        assertTrue(gateway.peak() <= 4, "peak was " + gateway.peak());
    }

    @Test
    void aLongSeriesOfRunsLeavesNoAlertBusyAndNoExtraThreads() throws Exception {
        int alerts = 2_000;
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao();
        for (long alert = 1; alert <= alerts; alert++) {
            dao.withAlert(alert, alert * 10 + 1, alert * 10 + 2);
        }
        Set<Thread> workers = ConcurrentHashMap.newKeySet();
        service = new DeliveryService(dao, (id, channel, destination, message) -> {
            workers.add(Thread.currentThread());
            return true;
        }, 4);

        List<Future<DispatchResult>> runs = new ArrayList<>();
        ExecutorService twentyCallers = Executors.newFixedThreadPool(20);
        try {
            for (long alert = 1; alert <= alerts; alert++) {
                long alertId = alert;
                runs.add(twentyCallers.submit(() -> service.dispatch(new DispatchRequest(alertId))));
            }
            for (int i = 0; i < alerts; i++) {
                assertEquals(DispatchResult.processed(i + 1, 2, 0), runs.get(i).get(WAIT_SECONDS, TimeUnit.SECONDS));
            }
        } finally {
            twentyCallers.shutdownNow();
        }

        assertEquals(4, workers.size(), "the same four workers served every run");
        for (long alert = 1; alert <= alerts; alert++) {
            assertEquals(DispatchResult.noWork(alert), service.dispatch(new DispatchRequest(alert)),
                    "an alert must not stay BUSY after its run");
        }
    }
}
