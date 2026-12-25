package warning.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import warning.security.SecurityConfig;
import warning.support.TestAccounts;
import warning.support.TestDatabase;
import warning.support.TestDatabase.StoredDelivery;

/**
 * The HTTP API end to end: real sign-in, the secured service, the simulator and real MySQL.
 * Requests go through the whole filter chain and controller without opening a network port.
 */
@SpringBootTest(properties = {TestAccounts.OPERATOR_PASSWORD_PROPERTY, TestAccounts.VIEWER_PASSWORD_PROPERTY})
@AutoConfigureMockMvc
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class DeliveryControllerTest {

    private static final RequestPostProcessor OPERATOR =
            httpBasic(SecurityConfig.OPERATOR_USERNAME, TestAccounts.OPERATOR_PASSWORD);
    private static final RequestPostProcessor VIEWER =
            httpBasic(SecurityConfig.VIEWER_USERNAME, TestAccounts.VIEWER_PASSWORD);

    private static JsonNode expected;

    @Autowired
    private MockMvc http;
    @Autowired
    private DataSource dataSource;

    @BeforeAll
    static void readExpectedValues() throws IOException {
        try (InputStream json = DeliveryControllerTest.class.getResourceAsStream("/expected-101.json")) {
            expected = new ObjectMapper().readTree(json);
        }
    }

    @BeforeEach
    void resetDatabase() {
        TestDatabase.reset(dataSource);
    }

    @Test
    void alert101OverHttpMatchesTheExpectedJsonBeforeAndAfterTwoRuns() throws Exception {
        http.perform(get("/alerts/101/summary").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(content().json(json("summaryBefore"), true));

        http.perform(post("/alerts/101/dispatch").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(content().json(json("firstDispatch"), true));
        http.perform(post("/alerts/101/dispatch").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(content().json(json("dispatchAfterCompletion"), true));

        http.perform(get("/alerts/101/summary").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(content().json(json("summaryAfter"), true));
        http.perform(get("/alerts/101/failures").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(content().json(json("failuresAfter"), true));
    }

    @Test
    void failuresArePagedByLimitAndOffset() throws Exception {
        http.perform(post("/alerts/101/dispatch").with(OPERATOR)).andExpect(status().isOk());

        http.perform(get("/alerts/101/failures?limit=2&offset=0").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].deliveryId").value(1002))
                .andExpect(jsonPath("$[1].deliveryId").value(1005));
        http.perform(get("/alerts/101/failures?limit=2&offset=2").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].deliveryId").value(1007));
        http.perform(get("/alerts/101/failures?limit=2&offset=4").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(content().json("[]", true));
    }

    @Test
    void aRequestWithoutValidCredentialsIsRefusedWith401() throws Exception {
        http.perform(get("/alerts/101/summary"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().exists("WWW-Authenticate"));
        http.perform(post("/alerts/101/dispatch").with(httpBasic(SecurityConfig.OPERATOR_USERNAME, "wrong")))
                .andExpect(status().isUnauthorized());

        assertEquals(new StoredDelivery("PENDING", null, 0), TestDatabase.delivery(dataSource, 1003));
    }

    @Test
    void aViewerMayReadButADispatchIsRefusedWith403() throws Exception {
        http.perform(get("/alerts/101/summary").with(VIEWER)).andExpect(status().isOk());
        http.perform(get("/alerts/101/failures").with(VIEWER)).andExpect(status().isOk());

        http.perform(post("/alerts/101/dispatch").with(VIEWER)).andExpect(status().isForbidden());
        assertEquals(new StoredDelivery("PENDING", null, 0), TestDatabase.delivery(dataSource, 1003),
                "a denied dispatch must not send or write anything");
    }

    @Test
    void invalidInputIsRefusedWith400() throws Exception {
        http.perform(get("/alerts/0/summary").with(OPERATOR))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("alertId must be positive, got 0"));
        http.perform(post("/alerts/-1/dispatch").with(OPERATOR)).andExpect(status().isBadRequest());
        http.perform(get("/alerts/101/failures?limit=51").with(OPERATOR)).andExpect(status().isBadRequest());
        http.perform(get("/alerts/101/failures?limit=0").with(OPERATOR)).andExpect(status().isBadRequest());
        http.perform(get("/alerts/101/failures?offset=-1").with(OPERATOR)).andExpect(status().isBadRequest());
        http.perform(get("/alerts/abc/summary").with(OPERATOR))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("alertId must be a whole number"));
    }

    @Test
    void anUnknownAlertIs404AndAnEmptyAlertIsNot() throws Exception {
        http.perform(get("/alerts/999/summary").with(OPERATOR))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Alert 999 does not exist"));
        http.perform(post("/alerts/999/dispatch").with(OPERATOR)).andExpect(status().isNotFound());
        http.perform(get("/alerts/999/failures").with(OPERATOR)).andExpect(status().isNotFound());

        http.perform(get("/alerts/103/summary").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(content().json("[]", true));
        http.perform(get("/alerts/103/failures").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(content().json("[]", true));
        http.perform(post("/alerts/103/dispatch").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("NO_WORK"));
    }

    @Test
    void dispatchOnlyAnswersToPost() throws Exception {
        http.perform(get("/alerts/101/dispatch").with(OPERATOR)).andExpect(status().isMethodNotAllowed());
        assertEquals(new StoredDelivery("PENDING", null, 0), TestDatabase.delivery(dataSource, 1003));
    }

    @Test
    void alertIdsAtTheEdgesOfTheNumberRange() throws Exception {
        http.perform(get("/alerts/1/summary").with(OPERATOR)).andExpect(status().isNotFound());
        http.perform(get("/alerts/" + Long.MAX_VALUE + "/summary").with(OPERATOR))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Alert " + Long.MAX_VALUE + " does not exist"));
        http.perform(get("/alerts/" + Long.MIN_VALUE + "/summary").with(OPERATOR)).andExpect(status().isBadRequest());
        // one more than the largest long: no longer a number the API can hold
        http.perform(get("/alerts/9223372036854775808/summary").with(OPERATOR))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("alertId must be a whole number"));
        http.perform(get("/alerts/101.5/summary").with(OPERATOR)).andExpect(status().isBadRequest());
        http.perform(get("/alerts/101abc/summary").with(OPERATOR)).andExpect(status().isBadRequest());
        http.perform(post("/alerts/abc/dispatch").with(OPERATOR)).andExpect(status().isBadRequest());
        http.perform(get("/alerts/abc/failures").with(OPERATOR)).andExpect(status().isBadRequest());
    }

    @Test
    void pageSizesAtBothEndsOfTheAllowedRange() throws Exception {
        http.perform(post("/alerts/101/dispatch").with(OPERATOR)).andExpect(status().isOk());

        http.perform(get("/alerts/101/failures?limit=1").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].deliveryId").value(1002));
        http.perform(get("/alerts/101/failures?limit=50").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));
        http.perform(get("/alerts/101/failures?offset=1").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].deliveryId").value(1005));
        http.perform(get("/alerts/101/failures?offset=3").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(content().json("[]", true));
        http.perform(get("/alerts/101/failures?offset=" + Integer.MAX_VALUE).with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(content().json("[]", true));
        // a parameter given without a value falls back to its default
        http.perform(get("/alerts/101/failures?limit=&offset=").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void pageValuesThatAreNotUsableNumbersAre400() throws Exception {
        http.perform(get("/alerts/101/failures?limit=abc").with(OPERATOR))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("limit must be a whole number"));
        http.perform(get("/alerts/101/failures?offset=abc").with(OPERATOR))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("offset must be a whole number"));
        http.perform(get("/alerts/101/failures?limit=2.5").with(OPERATOR)).andExpect(status().isBadRequest());
        http.perform(get("/alerts/101/failures?limit=2147483648").with(OPERATOR)).andExpect(status().isBadRequest());
        http.perform(get("/alerts/101/failures?offset=2147483648").with(OPERATOR)).andExpect(status().isBadRequest());
        http.perform(get("/alerts/101/failures?limit=-1").with(OPERATOR))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("limit must be between 1 and 50, got -1"));
        http.perform(get("/alerts/101/failures?limit=10&offset=-1").with(OPERATOR))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("offset must not be negative, got -1"));
    }

    @Test
    void inputIsCheckedBeforeTheAlertIsLookedUp() throws Exception {
        http.perform(get("/alerts/999/failures?limit=0").with(OPERATOR))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("limit must be between 1 and 50, got 0"));
        http.perform(get("/alerts/0/failures?limit=0").with(OPERATOR))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("alertId must be positive, got 0"));
    }

    @Test
    void anErrorBodyHasExactlyStatusErrorAndMessage() throws Exception {
        http.perform(get("/alerts/999/summary").with(OPERATOR))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"status": 404, "error": "Not Found", "message": "Alert 999 does not exist"}
                        """, true));
        http.perform(get("/alerts/101/failures?limit=51").with(OPERATOR))
                .andExpect(status().isBadRequest())
                .andExpect(content().json("""
                        {"status": 400, "error": "Bad Request", "message": "limit must be between 1 and 50, got 51"}
                        """, true));
    }

    @Test
    void addressesThatDoNotExistAre404AndStillNeedASignIn() throws Exception {
        http.perform(get("/").with(OPERATOR)).andExpect(status().isNotFound());
        http.perform(get("/alerts").with(OPERATOR)).andExpect(status().isNotFound());
        http.perform(get("/alerts/101").with(OPERATOR)).andExpect(status().isNotFound());
        http.perform(get("/alerts/101/unknown").with(OPERATOR)).andExpect(status().isNotFound());
        http.perform(get("/alerts/101/summary/extra").with(OPERATOR)).andExpect(status().isNotFound());

        http.perform(get("/alerts/101/unknown")).andExpect(status().isUnauthorized());
        http.perform(get("/alerts/abc/summary")).andExpect(status().isUnauthorized());
        http.perform(get("/alerts/999/summary")).andExpect(status().isUnauthorized());
    }

    @Test
    void everyOtherMethodIsRefusedWith405AndChangesNothing() throws Exception {
        http.perform(put("/alerts/101/dispatch").with(OPERATOR)).andExpect(status().isMethodNotAllowed());
        http.perform(delete("/alerts/101/dispatch").with(OPERATOR)).andExpect(status().isMethodNotAllowed());
        http.perform(post("/alerts/101/summary").with(OPERATOR)).andExpect(status().isMethodNotAllowed());
        http.perform(post("/alerts/101/failures").with(OPERATOR)).andExpect(status().isMethodNotAllowed());
        http.perform(delete("/alerts/101/failures").with(OPERATOR)).andExpect(status().isMethodNotAllowed());

        assertEquals(new StoredDelivery("PENDING", null, 0), TestDatabase.delivery(dataSource, 1003));
    }

    @Test
    void credentialsThatDoNotMatchAnAccountAre401() throws Exception {
        http.perform(get("/alerts/101/summary").with(httpBasic("nobody", TestAccounts.OPERATOR_PASSWORD)))
                .andExpect(status().isUnauthorized());
        // a real account with the other account's password
        http.perform(get("/alerts/101/summary")
                        .with(httpBasic(SecurityConfig.VIEWER_USERNAME, TestAccounts.OPERATOR_PASSWORD)))
                .andExpect(status().isUnauthorized());
        http.perform(get("/alerts/101/summary").with(httpBasic(SecurityConfig.OPERATOR_USERNAME, "")))
                .andExpect(status().isUnauthorized());
        http.perform(get("/alerts/101/summary").with(httpBasic("", "")))
                .andExpect(status().isUnauthorized());
        http.perform(get("/alerts/101/summary").header(HttpHeaders.AUTHORIZATION, "Basic not-base64!"))
                .andExpect(status().isUnauthorized());
        http.perform(get("/alerts/101/summary").header(HttpHeaders.AUTHORIZATION, "Basic b3BlcmF0b3I="))
                .andExpect(status().isUnauthorized()); // "operator" with no colon and no password
        http.perform(get("/alerts/101/summary").header(HttpHeaders.AUTHORIZATION, "Bearer some-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aViewersDispatchIsRefusedBeforeTheAlertIsLookedUp() throws Exception {
        // 403 and not 404: the role is checked before the service asks whether the alert exists
        http.perform(post("/alerts/999/dispatch").with(VIEWER)).andExpect(status().isForbidden());
        http.perform(post("/alerts/103/dispatch").with(VIEWER)).andExpect(status().isForbidden());
        // an invalid ID never reaches the role check: the request object cannot be built
        http.perform(post("/alerts/0/dispatch").with(VIEWER)).andExpect(status().isBadRequest());
    }

    @Test
    void noSessionOrCookieIsCreatedAndEveryRequestMustSignInAgain() throws Exception {
        MvcResult signedIn = http.perform(get("/alerts/101/summary").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                .andReturn();
        assertNull(signedIn.getRequest().getSession(false));

        http.perform(get("/alerts/101/summary")).andExpect(status().isUnauthorized());
    }

    @Test
    void aRequestBodyIsIgnoredTheAlertComesFromTheAddress() throws Exception {
        http.perform(post("/alerts/101/dispatch").with(OPERATOR)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"alertId\": 102}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alertId").value(101))
                .andExpect(jsonPath("$.attempted").value(8));
        http.perform(post("/alerts/101/dispatch").with(OPERATOR)
                        .contentType(MediaType.APPLICATION_JSON).content("this is not json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("NO_WORK"));

        assertEquals(new StoredDelivery("PENDING", null, 0), TestDatabase.delivery(dataSource, 2002),
                "alert 102 named in the body is not dispatched");
    }

    @Test
    void alertsStaySeparateOverHttp() throws Exception {
        http.perform(post("/alerts/102/dispatch").with(OPERATOR))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"alertId": 102, "outcome": "PROCESSED", "attempted": 6, "sent": 4, "failed": 2}
                        """, true));

        http.perform(get("/alerts/101/summary").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(content().json(json("summaryBefore"), true));
        http.perform(get("/alerts/102/failures").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].deliveryId").value(2001))
                .andExpect(jsonPath("$[2].deliveryId").value(2007));
    }

    private static String json(String field) {
        return expected.get(field).toString();
    }
}
