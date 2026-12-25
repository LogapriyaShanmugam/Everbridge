package warning.dto;

import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.hibernate.validator.constraints.Range;
import warning.validation.Constraints;

/** One page of an alert's failed deliveries: limit 1 to 50, zero-based offset. */
public record FailurePage(
        @Positive(message = Constraints.POSITIVE) long alertId,
        @Range(min = FailurePage.MIN_LIMIT, max = FailurePage.MAX_LIMIT, message = "must be between {min} and {max}") int limit,
        @PositiveOrZero(message = Constraints.NOT_NEGATIVE) int offset) {

    public static final int MIN_LIMIT = 1;
    public static final int MAX_LIMIT = 50;

    public FailurePage(long alertId, int limit, int offset) {
        this.alertId = alertId;
        this.limit = limit;
        this.offset = offset;
        Constraints.check(this);
    }
}
