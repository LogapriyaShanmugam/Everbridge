package warning.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import warning.validation.Constraints;

/** The warning.dispatch.* settings, bound and checked once at startup. */
@ConfigurationProperties("warning.dispatch")
public record DispatchProperties(
        @Min(value = 1, message = "must be at least 1") int maxConcurrentCalls,
        @NotNull @DurationMin(seconds = 0, message = Constraints.NOT_NEGATIVE) Duration shutdownTimeout) {

    public DispatchProperties(@DefaultValue("4") int maxConcurrentCalls,
                              @DefaultValue("30s") Duration shutdownTimeout) {
        this.maxConcurrentCalls = maxConcurrentCalls;
        this.shutdownTimeout = shutdownTimeout;
        Constraints.check(this);
    }
}
