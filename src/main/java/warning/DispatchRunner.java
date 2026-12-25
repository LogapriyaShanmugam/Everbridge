package warning;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import warning.dto.DispatchRequest;
import warning.dto.FailurePage;
import warning.service.AlertNotFoundException;
import warning.service.DeliveryOperations;

/**
 * Small command-line runner: given an alert ID it signs in with the configured account,
 * dispatches that alert and prints both reports. Without arguments it does nothing.
 * Expected refusals (bad argument, failed sign-in, missing role, unknown alert) print one line;
 * anything else propagates and fails the run.
 */
@Component
public class DispatchRunner implements ApplicationRunner {

    private final DeliveryOperations deliveries;
    private final AuthenticationManager authenticationManager;
    private final String username;
    private final String password;

    public DispatchRunner(DeliveryOperations deliveries,
                          AuthenticationManager authenticationManager,
                          @Value("${warning.cli.username:}") String username,
                          @Value("${warning.cli.password:}") String password) {
        this.deliveries = deliveries;
        this.authenticationManager = authenticationManager;
        this.username = username;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        if (arguments.getNonOptionArgs().isEmpty()) {
            return;
        }
        String argument = arguments.getNonOptionArgs().get(0);
        try {
            long alertId = Long.parseLong(argument);
            Authentication authentication = authenticationManager.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(username, password));
            // A fresh context, as Spring Security advises, so no other thread's context is modified.
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(authentication);
            SecurityContextHolder.setContext(context);
            System.out.println("Signed in as:   " + authentication.getName() + " " + authentication.getAuthorities());
            System.out.println("Summary before: " + deliveries.summary(alertId));
            System.out.println("Dispatch:       " + deliveries.dispatch(new DispatchRequest(alertId)));
            System.out.println("Summary after:  " + deliveries.summary(alertId));
            System.out.println("Failures:       " + deliveries.failures(new FailurePage(alertId, 50, 0)));
        } catch (NumberFormatException e) {
            System.err.println("Not an alert ID: " + argument);
        } catch (AuthenticationException e) {
            System.err.println("Sign-in failed for '" + username + "': " + e.getMessage());
        } catch (AccessDeniedException e) {
            System.err.println("Refused: this account may not perform that operation (" + e.getMessage() + ")");
        } catch (IllegalArgumentException | AlertNotFoundException e) {
            System.err.println("Refused: " + e.getMessage());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
