package warning;

import java.util.Arrays;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Spring Boot entry point with two modes. Without arguments it starts the HTTP API and keeps
 * running. With an alert ID argument it starts no web server, runs one dispatch (see
 * DispatchRunner) and exits.
 */
@SpringBootApplication
public class Application {

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(Application.class);
        if (hasAlertIdArgument(args)) {
            application.setWebApplicationType(WebApplicationType.NONE);
            application.run(args).close();
        } else {
            application.run(args);
        }
    }

    /** True if any argument is not a --option, which is what DispatchRunner reads as the alert ID. */
    private static boolean hasAlertIdArgument(String[] args) {
        return Arrays.stream(args).anyMatch(argument -> !argument.startsWith("--"));
    }
}
