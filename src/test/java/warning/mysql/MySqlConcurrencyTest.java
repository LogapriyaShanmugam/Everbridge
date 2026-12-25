package warning.mysql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import warning.dao.DeliveryDao;
import warning.dao.DeliveryOutcome;
import warning.dao.JdbcDeliveryDao;
import warning.dto.Channel;
import warning.dto.ChannelSummary;
import warning.dto.DispatchOutcome;
import warning.dto.DispatchRequest;
import warning.dto.DispatchResult;
import warning.service.DeliveryService;
import warning.service.DispatchFailedException;
import warning.support.ControlledGateway;
import warning.support.CrashingDispatcher;
import warning.support.TestAccounts;
import warning.support.TestDatabase;
import warning.support.TestDatabase.StoredDelivery;

/**
 * Concurrency that only a real database can show: connections, row locks, competing writers, a second
 * instance of the service, a killed process and a large batch.
 */
@SpringBootTest(properties = {TestAccounts.OPERATOR_PASSWORD_PROPERTY, TestAccounts.VIEWER_PASSWORD_PROPERTY})
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class MySqlConcurrencyTest {

    private static final long WAIT_SECONDS = 10;

    @Autowired
    private DataSource dataSource;
    @Autowired
    private JdbcDeliveryDao jdbcDao;
    @Autowired
    private DeliveryDao dao;

    private final ExecutorService callers = Executors.newCachedThreadPool();
    private ControlledGateway gateway = ControlledGateway.open();
    private DeliveryService service;

    @BeforeEach
    void resetDatabase() {
        TestDatabase.reset(dataSource);
    }

    @AfterEach
    void tearDown() {
        gateway.release();
        if (service != null) {
            service.close();
        }
        callers.shutdownNow();
    }

    @Test
    void noConnectionIsHeldWhileGatewayCallsAreOpen() throws Exception {
        gateway = ControlledGateway.holdingAll();
        service = new DeliveryService(dao, gateway, 4);
        Future<DispatchResult> run = callers.submit(() -> service.dispatch(new DispatchRequest(101)));
        assertTrue(gateway.awaitEntered(4, WAIT_SECONDS, TimeUnit.SECONDS));

        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
        assertEquals(0, pool.getHikariPoolMXBean().getActiveConnections(),
                "four calls are open, so any connection in use is being held across a call");

        gateway.release();
        assertEquals(DispatchResult.processed(101, 6, 2), run.get(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    @RepeatedTest(5)
    void simultaneousClicksOnTwoAlertsWriteEveryRowOnce() throws Exception {
        service = new DeliveryService(dao, gateway, 4);
        CyclicBarrier start = new CyclicBarrier(20);
        List<Future<DispatchResult>> clicks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            long alertId = 101 + i % 2;
            clicks.add(callers.submit(() -> {
                start.await(WAIT_SECONDS, TimeUnit.SECONDS);
                return service.dispatch(new DispatchRequest(alertId));
            }));
        }
        List<DispatchResult> processed = new ArrayList<>();
        for (Future<DispatchResult> click : clicks) {
            DispatchResult result = click.get(WAIT_SECONDS, TimeUnit.SECONDS);
            if (result.outcome() == DispatchOutcome.PROCESSED) {
                processed.add(result);
            }
        }

        assertEquals(2, processed.size(), "one run per alert: " + processed);
        assertTrue(processed.contains(DispatchResult.processed(101, 6, 2)));
        assertTrue(processed.contains(DispatchResult.processed(102, 4, 2)));
        assertEquals(14, gateway.totalCalls());
        assertTrue(gateway.peak() <= 4, "peak was " + gateway.peak());
        for (long id = 1001; id <= 1010; id++) {
            assertEquals(1, TestDatabase.delivery(dataSource, id).attemptCount(), "delivery " + id);
        }
        for (long id = 2001; id <= 2007; id++) {
            assertEquals(1, TestDatabase.delivery(dataSource, id).attemptCount(), "delivery " + id);
        }
    }

    @RepeatedTest(10)
    void ofSeveralWritersOnOneRowExactlyOneWins() throws Exception {
        int writers = 8;
        CyclicBarrier start = new CyclicBarrier(writers);
        List<Future<DeliveryOutcome>> writes = new ArrayList<>();
        for (int i = 0; i < writers; i++) {
            DeliveryOutcome outcome = i % 2 == 0 ? DeliveryOutcome.SENT : DeliveryOutcome.REJECTED;
            writes.add(callers.submit(() -> {
                start.await(WAIT_SECONDS, TimeUnit.SECONDS);
                jdbcDao.recordOutcome(1003, outcome);
                return outcome;
            }));
        }
        List<DeliveryOutcome> winners = new ArrayList<>();
        for (Future<DeliveryOutcome> write : writes) {
            try {
                winners.add(write.get(WAIT_SECONDS, TimeUnit.SECONDS));
            } catch (ExecutionException e) {
                assertInstanceOf(DataAccessException.class, e.getCause());
            }
        }

        assertEquals(1, winners.size(), "winners: " + winners);
        DeliveryOutcome winner = winners.get(0);
        assertEquals(new StoredDelivery(winner.status().name(), winner.errorCode(), 1),
                TestDatabase.delivery(dataSource, 1003), "the row holds the winner's outcome, written once");
    }

    @Test
    void aWriteWaitingForARowLockKeepsTheAlertBusyButNotTheReports() throws Exception {
        service = new DeliveryService(dao, gateway, 4);
        Future<DispatchResult> run;
        try (Connection other = dataSource.getConnection(); Statement statement = other.createStatement()) {
            other.setAutoCommit(false);
            try {
                statement.executeQuery("SELECT id FROM deliveries WHERE id = 1003 FOR UPDATE").close();

                run = callers.submit(() -> service.dispatch(new DispatchRequest(101)));
                assertTrue(gateway.awaitEntered(8, WAIT_SECONDS, TimeUnit.SECONDS), "every call was made");
                assertThrows(TimeoutException.class, () -> run.get(300, TimeUnit.MILLISECONDS),
                        "the run waits for the locked write");
                assertEquals(DispatchResult.busy(101), callers.submit(() -> service.dispatch(new DispatchRequest(101)))
                        .get(2, TimeUnit.SECONDS));

                List<ChannelSummary> during = callers.submit(() -> service.summary(101))
                        .get(2, TimeUnit.SECONDS); // a report is not blocked by the row lock
                assertEquals(List.of(Channel.EMAIL, Channel.SMS),
                        during.stream().map(ChannelSummary::channel).toList());
                assertTrue(during.get(1).pending() >= 1, "the locked delivery is still pending: " + during);
            } finally {
                other.rollback();
                other.setAutoCommit(true);
            }
        }
        assertEquals(DispatchResult.processed(101, 6, 2), run.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(new StoredDelivery("SENT", null, 1), TestDatabase.delivery(dataSource, 1003));
    }

    /**
     * The guard lives in one instance, as the brief specifies, so a second instance is not told BUSY and
     * does send again. What the database still guarantees is checked here: one write per row, and an
     * error for the instance that came second.
     */
    @Test
    void withTwoInstancesEachRowIsWrittenOnceAndTheLaterWriterGetsAnError() throws Exception {
        gateway = ControlledGateway.holdingAll();
        service = new DeliveryService(dao, gateway, 4);
        Future<DispatchResult> slow = callers.submit(() -> service.dispatch(new DispatchRequest(101)));
        assertTrue(gateway.awaitEntered(4, WAIT_SECONDS, TimeUnit.SECONDS));

        ControlledGateway otherGateway = ControlledGateway.open();
        try (DeliveryService otherInstance = new DeliveryService(dao, otherGateway, 4)) {
            assertEquals(DispatchResult.processed(101, 6, 2), otherInstance.dispatch(new DispatchRequest(101)));

            gateway.release();
            ExecutionException thrown = assertThrows(ExecutionException.class,
                    () -> slow.get(WAIT_SECONDS, TimeUnit.SECONDS));
            DispatchFailedException failure = assertInstanceOf(DispatchFailedException.class, thrown.getCause());
            assertEquals(0, failure.sent() + failure.failed(), "the later instance records nothing");
            assertEquals(DispatchResult.noWork(101), otherInstance.dispatch(new DispatchRequest(101)));
        }
        for (long id = 1003; id <= 1010; id++) {
            assertEquals(1, TestDatabase.delivery(dataSource, id).attemptCount(), "delivery " + id);
            assertEquals(2, gateway.callsById().get(id) + otherGateway.callsById().get(id),
                    "known limit: without a shared guard each instance sends " + id);
        }
    }

    @Test
    void afterTheProcessIsKilledSavedResultsStandAndOnlyUnsavedDeliveriesAreSentAgain() throws Exception {
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
        ProcessBuilder crash = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), CrashingDispatcher.class.getName());
        crash.environment().putAll(Map.of(
                "CLASSPATH", System.getProperty("java.class.path"),
                "CRASH_DB_URL", pool.getJdbcUrl(),
                "CRASH_DB_USER", pool.getUsername(),
                "CRASH_DB_PASSWORD", pool.getPassword()));
        Process process = crash.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "the process should have killed itself");
        } finally {
            process.destroyForcibly();
        }
        assertEquals(CrashingDispatcher.EXIT_CODE, process.exitValue());

        // 1003 to 1005 were saved; 1006 was accepted by the gateway but the process died before saving it.
        assertEquals(new StoredDelivery("SENT", null, 1), TestDatabase.delivery(dataSource, 1003));
        assertEquals(new StoredDelivery("SENT", null, 1), TestDatabase.delivery(dataSource, 1004));
        assertEquals(new StoredDelivery("FAILED", "REJECTED", 1), TestDatabase.delivery(dataSource, 1005));
        assertEquals(new StoredDelivery("PENDING", null, 0),
                TestDatabase.delivery(dataSource, CrashingDispatcher.LAST_SENT));

        service = new DeliveryService(dao, gateway, 4);
        assertEquals(DispatchResult.processed(101, 4, 1), service.dispatch(new DispatchRequest(101)));
        assertEquals(Map.of(1006L, 1, 1007L, 1, 1008L, 1, 1009L, 1, 1010L, 1), gateway.callsById(),
                "saved deliveries are not sent again; 1006 is, because its result was never saved");
    }

    @Test
    void aLargeBatchIsWrittenOnceWithEveryConnectionReturned() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO alerts (id, title, message) VALUES (900, 'Load', 'Load test')");
        List<Object[]> recipients = new ArrayList<>();
        List<Object[]> deliveries = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            recipients.add(new Object[] {1_000 + i, "Recipient " + i, "+1-555-0100", "r" + i + "@example.org"});
            deliveries.add(new Object[] {10_000 + 2 * i, 1_000 + i, "SMS"});
            deliveries.add(new Object[] {10_001 + 2 * i, 1_000 + i, "EMAIL"});
        }
        jdbc.batchUpdate("INSERT INTO recipients (id, display_name, phone, email) VALUES (?, ?, ?, ?)", recipients);
        jdbc.batchUpdate("INSERT INTO deliveries (id, alert_id, recipient_id, channel) VALUES (?, 900, ?, ?)",
                deliveries);

        service = new DeliveryService(dao, gateway, 4);
        CyclicBarrier start = new CyclicBarrier(50);
        List<Future<DispatchResult>> clicks = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            clicks.add(callers.submit(() -> {
                start.await(WAIT_SECONDS, TimeUnit.SECONDS);
                return service.dispatch(new DispatchRequest(900));
            }));
        }
        List<DispatchResult> processed = new ArrayList<>();
        for (Future<DispatchResult> click : clicks) {
            DispatchResult result = click.get(40, TimeUnit.SECONDS);
            if (result.outcome() == DispatchOutcome.PROCESSED) {
                processed.add(result);
            }
        }

        assertEquals(List.of(DispatchResult.processed(900, 1_600, 400)), processed);
        assertEquals(2_000, gateway.totalCalls());
        assertEquals(2_000, jdbc.queryForObject("SELECT COUNT(*) FROM deliveries WHERE alert_id = 900"
                + " AND status <> 'PENDING' AND attempt_count = 1", Integer.class));
        assertEquals(0, dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections());
        TestDatabase.reset(dataSource);
    }
}
