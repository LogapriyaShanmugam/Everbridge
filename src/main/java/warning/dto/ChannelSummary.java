package warning.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import warning.validation.Constraints;

/** Stored delivery counts for one channel of one alert; total covers every status. */
public record ChannelSummary(
        @NotNull Channel channel,
        @PositiveOrZero(message = Constraints.NOT_NEGATIVE) long total,
        @PositiveOrZero(message = Constraints.NOT_NEGATIVE) long pending,
        @PositiveOrZero(message = Constraints.NOT_NEGATIVE) long sent,
        @PositiveOrZero(message = Constraints.NOT_NEGATIVE) long failed) {

    public ChannelSummary(Channel channel, long total, long pending, long sent, long failed) {
        this.channel = channel;
        this.total = total;
        this.pending = pending;
        this.sent = sent;
        this.failed = failed;
        Constraints.check(this);
    }

    /** A rule that spans several fields. Private, so it is not part of the DTO's surface. */
    @AssertTrue(message = "total must equal pending plus sent plus failed")
    private boolean isTotalTheSumOfEveryStatus() {
        return total == pending + sent + failed;
    }
}
