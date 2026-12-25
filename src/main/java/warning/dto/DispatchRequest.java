package warning.dto;

import jakarta.validation.constraints.Positive;
import warning.validation.Constraints;

/** Asks for the pending deliveries of one alert to be dispatched. */
public record DispatchRequest(@Positive(message = Constraints.POSITIVE) long alertId) {

    public DispatchRequest(long alertId) {
        this.alertId = alertId;
        Constraints.check(this);
    }
}
