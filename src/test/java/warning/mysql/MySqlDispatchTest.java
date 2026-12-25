package warning.mysql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import warning.dao.DeliveryDao;
import warning.dao.DeliveryOutcome;
import warning.dao.JdbcDeliveryDao;
import warning.dao.PendingDelivery;
import warning.dto.Channel;
import warning.dto.ChannelSummary;
import warning.dto.DispatchRequest;
import warning.dto.DispatchResult;
import warning.dto.FailedDelivery;
import warning.dto.FailurePage;
import warning.service.AlertNotFoundException;
import warning.service.DeliveryService;
import warning.support.ControlledGateway;
import warning.support.TestAccounts;
import warning.support.TestDatabase;
import warning.support.TestDatabase.StoredDelivery;

/**
 * DAO and dispatch checks against a real MySQL 8 database, rebuilt from the db/ scripts before each
 * test. The Spring context supplies the DAOs; the service is built per test around a counting
 * gateway, so these tests exercise persistence and threading. Authorisation is covered in
 * SecurityIntegrationTest.
 */
@SpringBootTest(properties = {TestAccounts.OPERATOR_PASSWORD_PROPERTY, TestAccounts.VIEWER_PASSWORD_PROPERTY})
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class MySqlDispatchTest {

    private static final long WAIT_SECONDS = 10;

    private static JsonNode expected;

    @Autowired
    private DataSource dataSource;
    /** The plain JDBC DAO, for calling DAO methods directly. */
    @Autowired
    private JdbcDeliveryDao dao;
    /** The DAO the application uses: the JDBC DAO behind the cache. */
    @Autowired
    private DeliveryDao cachedDao;

    private final ExecutorService callers = Executors.newCachedThreadPool();
    private ControlledGateway gateway;
    private DeliveryService service;

    @BeforeAll
    static void readExpectedValues() throws IOException {
        try (InputStream json = MySqlDispatchTest.class.getResourceAsStream("/expected-101.json")) {
            expected = new ObjectMapper().readTree(json);
        }
    }

    @BeforeEach
    void setUp() {
        TestDatabase.reset(dataSource);
        gateway = ControlledGateway.open();
        service = new DeliveryService(cachedDao, gateway);
    }

    @AfterEach
    void tearDown() {
        gateway.release();
        service.close();
        callers.shutdownNow();
    }

    @Test
    void alert101BeforeAndAfterTwoRunsMatchesTheExpectedFile() throws Exception {
        assertEquals(expectedList("summaryBefore", ChannelSummary.class), service.summary(101));

        DispatchResult firstRun = service.dispatch(new DispatchRequest(101));
        assertEquals(expectedValue("firstDispatch", DispatchResult.class), firstRun);
        assertEquals(8, gateway.totalCalls());

        DispatchResult secondRun = service.dispatch(new DispatchRequest(101));
        assertEquals(expectedValue("dispatchAfterCompletion", DispatchResult.class), secondRun);
        assertEquals(8, gateway.totalCalls(), "the second run must not call the gateway");

        List<ChannelSummary> after = service.summary(101);
        assertEquals(expectedList("summaryAfter", ChannelSummary.class), after);
        assertEquals(10, after.stream().mapToLong(ChannelSummary::total).sum());
        assertEquals(7, after.stream().mapToLong(ChannelSummary::sent).sum());
        assertEquals(3, after.stream().mapToLong(ChannelSummary::failed).sum());
        assertEquals(0, after.stream().mapToLong(ChannelSummary::pending).sum());

        assertEquals(expectedList("failuresAfter", FailedDelivery.class),
                service.failures(new FailurePage(101, 50, 0)));
    }

    @Test
    void outcomesArePersistedWithErrorCodeAndAttemptCount() {
        service.dispatch(new DispatchRequest(101));

        assertEquals(new StoredDelivery("FAILED", "REJECTED", 1), TestDatabase.delivery(dataSource, 1005));
        assertEquals(new StoredDelivery("FAILED", "IO_ERROR", 1), TestDatabase.delivery(dataSource, 1007));
        for (long id : new long[] {1003, 1004, 1006, 1008, 1009, 1010}) {
            assertEquals(new StoredDelivery("SENT", null, 1), TestDatabase.delivery(dataSource, id));
        }
        // The two rows that were not PENDING are untouched.
        assertEquals(new StoredDelivery("SENT", null, 1), TestDatabase.delivery(dataSource, 1001));
        assertEquals(new StoredDelivery("FAILED", "IO_ERROR", 1), TestDatabase.delivery(dataSource, 1002));
        assertFalse(gateway.callsById().containsKey(1001L));
        assertFalse(gateway.callsById().containsKey(1002L));
    }

    @Test
    void eachDeliveryGoesToTheDestinationOfItsOwnChannel() {
        List<PendingDelivery> pending = dao.findPending(101);

        assertEquals(List.of(1003L, 1004L, 1005L, 1006L, 1007L, 1008L, 1009L, 1010L),
                pending.stream().map(PendingDelivery::deliveryId).toList());
        assertEquals(new PendingDelivery(1003, Channel.SMS, "+1-555-0102",
                "DRILL: River level rising. Move to higher ground. This is a drill."), pending.get(0));
        assertEquals(Channel.EMAIL, pending.get(1).channel());
        assertEquals("bilal.khan@example.org", pending.get(1).destination());

        service.dispatch(new DispatchRequest(101));
        Map<Long, String> sentTo = gateway.destinationsById();
        assertEquals("SMS:+1-555-0105", sentTo.get(1009L));
        assertEquals("EMAIL:esther.paul@example.org", sentTo.get(1010L));
    }

    @Test
    void failuresArePagedInDeliveryIdOrder() {
        service.dispatch(new DispatchRequest(101));

        List<FailedDelivery> firstPage = service.failures(new FailurePage(101, 2, 0));
        List<FailedDelivery> secondPage = service.failures(new FailurePage(101, 2, 2));

        assertEquals(List.of(
                new FailedDelivery(1002, "Asha Raman", Channel.EMAIL, "IO_ERROR"),
                new FailedDelivery(1005, "Chitra Iyer", Channel.SMS, "REJECTED")), firstPage);
        assertEquals(List.of(new FailedDelivery(1007, "Dev Malhotra", Channel.SMS, "IO_ERROR")), secondPage);
        assertEquals(List.of(), service.failures(new FailurePage(101, 2, 4)), "past the end is an empty list");
    }

    @Test
    void anInvalidPageIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> service.failures(new FailurePage(101, 0, 0)));
        assertThrows(IllegalArgumentException.class, () -> service.failures(new FailurePage(101, 51, 0)));
        assertThrows(IllegalArgumentException.class, () -> service.failures(new FailurePage(101, 2, -1)));
    }

    @Test
    void anUnknownAlertIsADistinctError() {
        assertThrows(AlertNotFoundException.class, () -> service.dispatch(new DispatchRequest(999)));
        assertThrows(AlertNotFoundException.class, () -> service.summary(999));
        assertThrows(AlertNotFoundException.class, () -> service.failures(new FailurePage(999, 10, 0)));
        assertEquals(0, gateway.totalCalls());
    }

    @Test
    void anEmptyAlertHasNoWorkAndEmptyReports() {
        assertEquals(DispatchResult.noWork(103), service.dispatch(new DispatchRequest(103)));
        assertEquals(List.of(), service.summary(103));
        assertEquals(List.of(), service.failures(new FailurePage(103, 10, 0)));
        assertEquals(0, gateway.totalCalls());
    }

    @Test
    void alertsStaySeparate() {
        List<ChannelSummary> alert102Before = service.summary(102);
        assertEquals(List.of(
                new ChannelSummary(Channel.EMAIL, 3, 2, 0, 1),
                new ChannelSummary(Channel.SMS, 4, 4, 0, 0)), alert102Before);

        service.dispatch(new DispatchRequest(101));
        assertEquals(alert102Before, service.summary(102), "dispatching 101 must not touch 102");

        assertEquals(DispatchResult.processed(102, 4, 2), service.dispatch(new DispatchRequest(102)));
        assertEquals(List.of(
                new FailedDelivery(2001, "Asha Raman", Channel.EMAIL, "REJECTED"),
                new FailedDelivery(2005, "Chitra Iyer", Channel.SMS, "REJECTED"),
                new FailedDelivery(2007, "Farid Noor", Channel.SMS, "IO_ERROR")),
                service.failures(new FailurePage(102, 50, 0)));
        assertEquals(3, service.failures(new FailurePage(101, 50, 0)).size());
    }

    @Test
    void recordingAnOutcomeRequiresExactlyOnePendingRow() {
        dao.recordOutcome(1003, DeliveryOutcome.SENT);
        assertEquals(new StoredDelivery("SENT", null, 1), TestDatabase.delivery(dataSource, 1003));

        assertThrows(DataAccessException.class, () -> dao.recordOutcome(1003, DeliveryOutcome.REJECTED),
                "a row that is no longer PENDING must not be overwritten");
        assertThrows(DataAccessException.class, () -> dao.recordOutcome(424242, DeliveryOutcome.SENT));
        assertEquals(new StoredDelivery("SENT", null, 1), TestDatabase.delivery(dataSource, 1003));
    }

    @Test
    void anOverlappingDispatchIsBusyAgainstMySqlAndNothingIsSentTwice() throws Exception {
        service.close();
        gateway = ControlledGateway.holdingAll();
        service = new DeliveryService(cachedDao, gateway, 4);

        Future<DispatchResult> first = callers.submit(() -> service.dispatch(new DispatchRequest(101)));
        assertTrue(gateway.awaitEntered(4, WAIT_SECONDS, TimeUnit.SECONDS));

        assertEquals(expectedValue("overlappingDispatch", DispatchResult.class),
                callers.submit(() -> service.dispatch(new DispatchRequest(101))).get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(new StoredDelivery("PENDING", null, 0), TestDatabase.delivery(dataSource, 1003),
                "no row is written while its gateway call is still open");

        gateway.release();
        assertEquals(DispatchResult.processed(101, 6, 2), first.get(WAIT_SECONDS, TimeUnit.SECONDS));
        assertEquals(4, gateway.peak());
        gateway.callsById().forEach((id, calls) -> assertEquals(1, calls, "delivery " + id));
        for (long id = 1003; id <= 1010; id++) {
            assertEquals(1, TestDatabase.delivery(dataSource, id).attemptCount(), "delivery " + id);
        }
    }

    private static <T> T expectedValue(String field, Class<T> type) throws IOException {
        return new ObjectMapper().treeToValue(expected.get(field), type);
    }

    private static <T> List<T> expectedList(String field, Class<T> type) throws IOException {
        List<T> values = new ArrayList<>();
        for (JsonNode node : expected.get(field)) {
            values.add(new ObjectMapper().treeToValue(node, type));
        }
        return values;
    }
}
