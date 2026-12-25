package warning.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import warning.gateway.DeliveryGateway;
import warning.security.SecurityConfig;
import warning.support.ControlledGateway;
import warning.support.TestAccounts;
import warning.support.TestDatabase;
import warning.support.TestDatabase.StoredDelivery;

/**
 * The HTTP API when a dispatch goes wrong or overlaps. The application runs with a gateway the test
 * can swap, so a worker failure and a held-open call are produced on demand, against real MySQL.
 */
@SpringBootTest(properties = {TestAccounts.OPERATOR_PASSWORD_PROPERTY, TestAccounts.VIEWER_PASSWORD_PROPERTY})
@AutoConfigureMockMvc
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class DeliveryControllerFaultTest {

    private static final long WAIT_SECONDS = 10;
    private static final String CAUSE_TEXT = "gateway exploded";
    private static final RequestPostProcessor OPERATOR =
            httpBasic(SecurityConfig.OPERATOR_USERNAME, TestAccounts.OPERATOR_PASSWORD);
    private static final RequestPostProcessor VIEWER =
            httpBasic(SecurityConfig.VIEWER_USERNAME, TestAccounts.VIEWER_PASSWORD);

    /** Replaces the simulator in this test's application context. */
    @TestConfiguration
    static class GatewayConfig {

        @Bean
        @Primary
        SwitchableGateway switchableGateway() {
            return new SwitchableGateway();
        }
    }

    /** Forwards every call to whichever gateway the current test has chosen. */
    static final class SwitchableGateway implements DeliveryGateway {

        private volatile DeliveryGateway target = ControlledGateway.open();

        void use(DeliveryGateway gateway) {
            target = gateway;
        }

        @Override
        public boolean send(long deliveryId, String channel, String destination, String message) throws IOException {
            return target.send(deliveryId, channel, destination, message);
        }
    }

    @Autowired
    private MockMvc http;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private SwitchableGateway gateway;

    private final ExecutorService callers = Executors.newCachedThreadPool();
    private ControlledGateway held;

    @BeforeEach
    void setUp() {
        TestDatabase.reset(dataSource);
        gateway.use(ControlledGateway.open());
    }

    @AfterEach
    void tearDown() {
        if (held != null) {
            held.release();
        }
        callers.shutdownNow();
    }

    @Test
    void aWorkerFailureIs500WithTheCountsAndKeepsTheCompletedWrites() throws Exception {
        gateway.use(failingFor(1006));

        http.perform(post("/alerts/101/dispatch").with(OPERATOR))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"status": 500, "error": "Internal Server Error",
                         "message": "Dispatch for alert 101 failed after recording 5 sent and 2 failed deliveries"}
                        """, true));

        assertEquals(new StoredDelivery("PENDING", null, 0), TestDatabase.delivery(dataSource, 1006),
                "the delivery whose call failed unexpectedly is left for a later run");
        assertEquals(new StoredDelivery("FAILED", "REJECTED", 1), TestDatabase.delivery(dataSource, 1005));
        assertEquals(new StoredDelivery("FAILED", "IO_ERROR", 1), TestDatabase.delivery(dataSource, 1007));
        for (long id : new long[] {1003, 1004, 1008, 1009, 1010}) {
            assertEquals(new StoredDelivery("SENT", null, 1), TestDatabase.delivery(dataSource, id), "delivery " + id);
        }
    }

    @Test
    void theErrorBodyDoesNotRevealTheCause() throws Exception {
        gateway.use(failingFor(1006));

        String body = http.perform(post("/alerts/101/dispatch").with(OPERATOR))
                .andExpect(status().isInternalServerError())
                .andReturn().getResponse().getContentAsString();

        assertFalse(body.contains(CAUSE_TEXT), body);
        assertFalse(body.contains("Exception"), body);
        assertFalse(body.contains("trace"), body);
    }

    @Test
    void afterA500TheAlertIsNotLeftBusyAndARetrySendsOnlyWhatIsStillPending() throws Exception {
        gateway.use(failingFor(1006));
        http.perform(post("/alerts/101/dispatch").with(OPERATOR)).andExpect(status().isInternalServerError());

        http.perform(get("/alerts/101/summary").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        [{"channel": "EMAIL", "total": 5, "pending": 1, "sent": 3, "failed": 1},
                         {"channel": "SMS",   "total": 5, "pending": 0, "sent": 3, "failed": 2}]
                        """, true));

        ControlledGateway healthy = ControlledGateway.open();
        gateway.use(healthy);
        http.perform(post("/alerts/101/dispatch").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"alertId": 101, "outcome": "PROCESSED", "attempted": 1, "sent": 1, "failed": 0}
                        """, true));
        assertEquals(java.util.Map.of(1006L, 1), healthy.callsById(), "only the leftover delivery is sent again");
        http.perform(post("/alerts/101/dispatch").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("NO_WORK"));
    }

    @Test
    void whenEveryCallFailsUnexpectedlyTheAnswerIs500WithZeroCountsAndNothingIsWritten() throws Exception {
        gateway.use((deliveryId, channel, destination, message) -> {
            throw new IllegalStateException(CAUSE_TEXT);
        });

        http.perform(post("/alerts/101/dispatch").with(OPERATOR))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message")
                        .value("Dispatch for alert 101 failed after recording 0 sent and 0 failed deliveries"));

        for (long id = 1003; id <= 1010; id++) {
            assertEquals(new StoredDelivery("PENDING", null, 0), TestDatabase.delivery(dataSource, id), "delivery " + id);
        }
    }

    @Test
    void aFailureInOneAlertDoesNotAffectAnother() throws Exception {
        gateway.use(failingFor(1006));

        http.perform(post("/alerts/101/dispatch").with(OPERATOR)).andExpect(status().isInternalServerError());
        http.perform(post("/alerts/102/dispatch").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"alertId": 102, "outcome": "PROCESSED", "attempted": 6, "sent": 4, "failed": 2}
                        """, true));
    }

    @Test
    void anOverlappingDispatchOverHttpIsBusyWith200AndReportsStillAnswer() throws Exception {
        held = ControlledGateway.holdingAll();
        gateway.use(held);

        Future<MockHttpServletResponse> first = callers.submit(
                () -> http.perform(post("/alerts/101/dispatch").with(OPERATOR)).andReturn().getResponse());
        assertTrue(held.awaitEntered(4, WAIT_SECONDS, TimeUnit.SECONDS));

        http.perform(post("/alerts/101/dispatch").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"alertId": 101, "outcome": "BUSY", "attempted": 0, "sent": 0, "failed": 0}
                        """, true));
        http.perform(get("/alerts/101/summary").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].pending").value(4))
                .andExpect(jsonPath("$[1].pending").value(4));
        http.perform(get("/alerts/101/failures").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));

        held.release();
        MockHttpServletResponse finished = first.get(WAIT_SECONDS, TimeUnit.SECONDS);
        assertEquals(200, finished.getStatus());
        assertEquals("{\"alertId\":101,\"outcome\":\"PROCESSED\",\"attempted\":8,\"sent\":6,\"failed\":2}",
                finished.getContentAsString());
        held.callsById().forEach((id, calls) -> assertEquals(1, calls, "delivery " + id));

        http.perform(post("/alerts/101/dispatch").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("NO_WORK"));
    }

    /** Answers like the simulator, except that one delivery's call fails in a way no gateway should. */
    private static DeliveryGateway failingFor(long failingId) {
        ControlledGateway simulator = ControlledGateway.open();
        return (deliveryId, channel, destination, message) -> {
            if (deliveryId == failingId) {
                throw new IllegalStateException(CAUSE_TEXT);
            }
            return simulator.send(deliveryId, channel, destination, message);
        };
    }
}
