package warning.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.ServletException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import warning.dao.DeliveryDao;
import warning.dao.DeliveryOutcome;
import warning.dao.DeliveryStatus;
import warning.dao.JdbcDeliveryDao;
import warning.dao.PendingDelivery;
import warning.dto.ChannelSummary;
import warning.dto.FailedDelivery;
import warning.service.DeliveryService;
import warning.support.ControlledGateway;
import warning.support.InMemoryDeliveryDao;

/**
 * 503 answers: the service has been closed, or the database cannot be reached. Uses the real
 * controller, error handler and service around a DAO the test controls, with no Spring context
 * and no working database; sign-in is covered in DeliveryControllerTest.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ServiceUnavailableTest {

    private static final String DATABASE_UNAVAILABLE = """
            {"status": 503, "error": "Service Unavailable", "message": "The database is unavailable; try again later"}
            """;
    private static final String SHUTTING_DOWN = """
            {"status": 503, "error": "Service Unavailable", "message": "The service is shutting down; try again later"}
            """;

    private final ControlledGateway gateway = ControlledGateway.open();
    private DeliveryService service;

    @AfterEach
    void closeService() {
        if (service != null) {
            service.close();
        }
    }

    @Test
    void aClosedServiceIs503OnAllThreeOperationsAndTouchesNothing() throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, 11, 12);
        MockMvc http = apiOver(dao);
        service.close();

        http.perform(post("/alerts/101/dispatch")).andExpect(status().isServiceUnavailable())
                .andExpect(content().json(SHUTTING_DOWN, true));
        http.perform(get("/alerts/101/summary")).andExpect(status().isServiceUnavailable())
                .andExpect(content().json(SHUTTING_DOWN, true));
        http.perform(get("/alerts/101/failures")).andExpect(status().isServiceUnavailable())
                .andExpect(content().json(SHUTTING_DOWN, true));

        assertEquals(0, dao.calls(), "a closed service must not query");
        assertEquals(0, gateway.totalCalls(), "a closed service must not send");
    }

    @Test
    void invalidInputIsStill400OnAClosedService() throws Exception {
        MockMvc http = apiOver(new InMemoryDeliveryDao().withAlert(101, 11));
        service.close();

        http.perform(get("/alerts/0/summary")).andExpect(status().isBadRequest());
        http.perform(get("/alerts/101/failures?limit=51")).andExpect(status().isBadRequest());
    }

    @Test
    void anUnreachableDatabaseIs503OnAllThreeOperations() throws Exception {
        MockMvc http = apiOver(unreachableDatabase());

        http.perform(get("/alerts/101/summary")).andExpect(status().isServiceUnavailable())
                .andExpect(content().json(DATABASE_UNAVAILABLE, true));
        http.perform(get("/alerts/101/failures")).andExpect(status().isServiceUnavailable())
                .andExpect(content().json(DATABASE_UNAVAILABLE, true));
        http.perform(post("/alerts/101/dispatch")).andExpect(status().isServiceUnavailable())
                .andExpect(content().json(DATABASE_UNAVAILABLE, true));

        assertEquals(0, gateway.totalCalls(), "nothing is sent when the pending rows cannot be read");
    }

    @Test
    void theAnswerForAnUnreachableDatabaseRevealsNoConnectionDetails() throws Exception {
        MockMvc http = apiOver(unreachableDatabase());

        String body = http.perform(get("/alerts/101/summary"))
                .andExpect(status().isServiceUnavailable())
                .andReturn().getResponse().getContentAsString();

        for (String secret : List.of("127.0.0.1", "jdbc", "mysql", "Exception", "Communications")) {
            assertFalse(body.contains(secret), body);
        }
    }

    @Test
    void invalidInputIsStill400WhenTheDatabaseIsUnreachable() throws Exception {
        MockMvc http = apiOver(unreachableDatabase());

        http.perform(get("/alerts/0/summary")).andExpect(status().isBadRequest());
        http.perform(post("/alerts/-5/dispatch")).andExpect(status().isBadRequest());
        http.perform(get("/alerts/101/failures?offset=-1")).andExpect(status().isBadRequest());
    }

    @Test
    void aDatabaseLostWhileSavingOutcomesIs503WithTheCountsAndTheAlertIsNotLeftBusy() throws Exception {
        InMemoryDeliveryDao reads = new InMemoryDeliveryDao().withAlert(101, 11, 12, 13);
        MockMvc http = apiOver(new WritesTo(unreachableDatabase(), reads));

        for (int attempt = 0; attempt < 2; attempt++) {
            http.perform(post("/alerts/101/dispatch"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(content().json("""
                            {"status": 503, "error": "Service Unavailable",
                             "message": "Dispatch for alert 101 failed after recording 0 sent and 0 failed deliveries: the database is unavailable"}
                            """, true));
        }
        for (long id : new long[] {11, 12, 13}) {
            assertEquals(DeliveryStatus.PENDING, reads.statusOf(id), "delivery " + id);
        }
    }

    @Test
    void oneLostWriteIs503AndTheOtherOutcomesAreKept() throws Exception {
        InMemoryDeliveryDao dao = new InMemoryDeliveryDao().withAlert(101, 11, 12, 13, 15);
        dao.failWritesFor(12);
        MockMvc http = apiOver(dao);

        http.perform(post("/alerts/101/dispatch"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("Dispatch for alert 101 failed after recording 2 sent and 1 "
                        + "failed deliveries: the database is unavailable"));

        assertEquals(DeliveryStatus.SENT, dao.statusOf(11));
        assertEquals(DeliveryStatus.PENDING, dao.statusOf(12));
        assertEquals(DeliveryStatus.SENT, dao.statusOf(13));
        assertEquals(DeliveryStatus.FAILED, dao.statusOf(15));

        // the database is back: a retry sends only the delivery whose write was lost
        dao.clearWriteFailures();
        http.perform(post("/alerts/101/dispatch"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"alertId": 101, "outcome": "PROCESSED", "attempted": 1, "sent": 1, "failed": 0}
                        """, true));
    }

    @Test
    void aDatabaseTimeoutIs503() throws Exception {
        MockMvc http = apiOver(new Failing(new QueryTimeoutException("statement timed out")));

        http.perform(get("/alerts/101/summary")).andExpect(status().isServiceUnavailable())
                .andExpect(content().json(DATABASE_UNAVAILABLE, true));
        http.perform(post("/alerts/101/dispatch")).andExpect(status().isServiceUnavailable())
                .andExpect(content().json(DATABASE_UNAVAILABLE, true));
    }

    @Test
    void aDatabaseErrorThatIsNotAnOutageIsNotReportedAs503() {
        MockMvc http = apiOver(new Failing(new DataIntegrityViolationException("constraint broken")));

        // Not handled by ApiExceptionHandler: it reaches the server as an ordinary failure (500).
        ServletException unhandled = assertThrows(ServletException.class,
                () -> http.perform(get("/alerts/101/summary")));
        assertInstanceOf(DataIntegrityViolationException.class, unhandled.getCause());
    }

    /** The real controller and error handler over a real service that uses the given DAO. */
    private MockMvc apiOver(DeliveryDao dao) {
        service = new DeliveryService(dao, gateway);
        return MockMvcBuilders.standaloneSetup(new DeliveryController(service))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();
    }

    /** The real JDBC DAO pointed at a port where nothing listens, so every call fails to connect. */
    private static JdbcDeliveryDao unreachableDatabase() {
        DriverManagerDataSource nowhere = new DriverManagerDataSource(
                "jdbc:mysql://127.0.0.1:1/none?connectTimeout=2000", "nobody", "nothing");
        return new JdbcDeliveryDao(new JdbcTemplate(nowhere),
                new TransactionTemplate(new DataSourceTransactionManager(nowhere)));
    }

    /** Reads from one DAO and saves outcomes to another: the database goes away mid-dispatch. */
    private record WritesTo(DeliveryDao writes, DeliveryDao reads) implements DeliveryDao {

        @Override
        public boolean alertExists(long alertId) {
            return reads.alertExists(alertId);
        }

        @Override
        public List<PendingDelivery> findPending(long alertId) {
            return reads.findPending(alertId);
        }

        @Override
        public void recordOutcome(long deliveryId, DeliveryOutcome outcome) {
            writes.recordOutcome(deliveryId, outcome);
        }

        @Override
        public List<ChannelSummary> summariseByChannel(long alertId) {
            return reads.summariseByChannel(alertId);
        }

        @Override
        public List<FailedDelivery> findFailures(long alertId, int limit, int offset) {
            return reads.findFailures(alertId, limit, offset);
        }
    }

    /** Every call fails with the given exception. */
    private record Failing(RuntimeException failure) implements DeliveryDao {

        @Override
        public boolean alertExists(long alertId) {
            throw failure;
        }

        @Override
        public List<PendingDelivery> findPending(long alertId) {
            throw failure;
        }

        @Override
        public void recordOutcome(long deliveryId, DeliveryOutcome outcome) {
            throw failure;
        }

        @Override
        public List<ChannelSummary> summariseByChannel(long alertId) {
            throw failure;
        }

        @Override
        public List<FailedDelivery> findFailures(long alertId, int limit, int offset) {
            throw failure;
        }
    }
}
