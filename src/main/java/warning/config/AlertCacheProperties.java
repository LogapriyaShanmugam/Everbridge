package warning.config;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import warning.validation.Constraints;

/** The warning.cache.known-alerts.* settings: how many alert IDs are remembered and for how long. */
@ConfigurationProperties("warning.cache.known-alerts")
public record AlertCacheProperties(
        @PositiveOrZero(message = Constraints.NOT_NEGATIVE) long maxEntries,
        @NotNull @DurationMin(seconds = 0, message = Constraints.NOT_NEGATIVE) Duration timeToLive) {

    public AlertCacheProperties(@DefaultValue("10000") long maxEntries,
                                @DefaultValue("10m") Duration timeToLive) {
        this.maxEntries = maxEntries;
        this.timeToLive = timeToLive;
        Constraints.check(this);
    }
}
