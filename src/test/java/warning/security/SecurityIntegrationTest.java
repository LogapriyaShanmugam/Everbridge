package warning.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.test.context.support.WithMockUser;
import warning.dto.DispatchRequest;
import warning.dto.DispatchResult;
import warning.dto.FailurePage;
import warning.service.AlertNotFoundException;
import warning.service.DeliveryOperations;
import warning.support.TestAccounts;
import warning.support.TestDatabase;
import warning.support.TestDatabase.StoredDelivery;

/** The fully wired application: who may call what, through the secured Spring bean and real MySQL. */
@SpringBootTest(properties = {TestAccounts.OPERATOR_PASSWORD_PROPERTY, TestAccounts.VIEWER_PASSWORD_PROPERTY})
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class SecurityIntegrationTest {

    @Autowired
    private DeliveryOperations deliveries;
    @Autowired
    private AuthenticationManager authenticationManager;
    @Autowired
    private UserDetailsService users;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private DataSource dataSource;

    @BeforeEach
    void resetDatabase() {
        TestDatabase.reset(dataSource);
    }

    @Test
    void theInjectedServiceIsASecurityProxy() {
        assertTrue(AopUtils.isJdkDynamicProxy(deliveries));
    }

    @Test
    void anUnauthenticatedCallerIsRejectedBeforeAnythingHappens() {
        assertThrows(AuthenticationCredentialsNotFoundException.class,
                () -> deliveries.dispatch(new DispatchRequest(101)));
        assertThrows(AuthenticationCredentialsNotFoundException.class, () -> deliveries.summary(101));
        assertThrows(AuthenticationCredentialsNotFoundException.class,
                () -> deliveries.failures(new FailurePage(101, 10, 0)));

        assertEquals(new StoredDelivery("PENDING", null, 0), TestDatabase.delivery(dataSource, 1003));
    }

    @Test
    @WithMockUser(roles = Roles.VIEWER)
    void aViewerMayReadReportsButNotDispatch() {
        assertEquals(2, deliveries.summary(101).size());
        assertEquals(1, deliveries.failures(new FailurePage(101, 10, 0)).size());

        assertThrows(AccessDeniedException.class, () -> deliveries.dispatch(new DispatchRequest(101)));
        assertEquals(new StoredDelivery("PENDING", null, 0), TestDatabase.delivery(dataSource, 1003),
                "a denied dispatch must not send or write anything");
    }

    @Test
    @WithMockUser(roles = Roles.OPERATOR)
    void anOperatorMayDispatchAndReadReports() {
        assertEquals(DispatchResult.processed(101, 6, 2), deliveries.dispatch(new DispatchRequest(101)));
        assertEquals(DispatchResult.noWork(101), deliveries.dispatch(new DispatchRequest(101)));

        assertEquals(7, deliveries.summary(101).stream().mapToLong(summary -> summary.sent()).sum());
        assertEquals(3, deliveries.failures(new FailurePage(101, 50, 0)).size());
    }

    @Test
    @WithMockUser(roles = Roles.OPERATOR)
    void validationAndUnknownAlertErrorsStillReachAnAuthorisedCaller() {
        assertThrows(IllegalArgumentException.class, () -> deliveries.summary(0));
        assertThrows(AlertNotFoundException.class, () -> deliveries.summary(999));
        assertEquals(List.of(), deliveries.summary(103));
    }

    @Test
    @WithMockUser(roles = "AUDITOR")
    void anUnrelatedRoleIsDeniedEverything() {
        assertThrows(AccessDeniedException.class, () -> deliveries.dispatch(new DispatchRequest(101)));
        assertThrows(AccessDeniedException.class, () -> deliveries.summary(101));
        assertThrows(AccessDeniedException.class, () -> deliveries.failures(new FailurePage(101, 10, 0)));
    }

    @Test
    void theConfiguredAccountsAuthenticateWithTheirRoles() {
        Authentication operator = authenticationManager.authenticate(UsernamePasswordAuthenticationToken
                .unauthenticated(SecurityConfig.OPERATOR_USERNAME, TestAccounts.OPERATOR_PASSWORD));
        Authentication viewer = authenticationManager.authenticate(UsernamePasswordAuthenticationToken
                .unauthenticated(SecurityConfig.VIEWER_USERNAME, TestAccounts.VIEWER_PASSWORD));

        assertTrue(operator.isAuthenticated());
        assertEquals(List.of("ROLE_OPERATOR"), authorities(operator));
        assertEquals(List.of("ROLE_VIEWER"), authorities(viewer));
    }

    @Test
    void aWrongPasswordOrUnknownUserIsRejected() {
        assertThrows(BadCredentialsException.class, () -> authenticationManager.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(SecurityConfig.OPERATOR_USERNAME, "wrong")));
        assertThrows(BadCredentialsException.class, () -> authenticationManager.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated("nobody", TestAccounts.OPERATOR_PASSWORD)));
    }

    @Test
    void passwordsAreStoredHashed() {
        String stored = users.loadUserByUsername(SecurityConfig.OPERATOR_USERNAME).getPassword();

        assertNotEquals(TestAccounts.OPERATOR_PASSWORD, stored);
        assertTrue(stored.startsWith("$2"), "expected a BCrypt hash");
        assertTrue(passwordEncoder.matches(TestAccounts.OPERATOR_PASSWORD, stored));
        assertFalse(passwordEncoder.matches(TestAccounts.VIEWER_PASSWORD, stored));
    }

    private static List<String> authorities(Authentication authentication) {
        return authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
    }
}
