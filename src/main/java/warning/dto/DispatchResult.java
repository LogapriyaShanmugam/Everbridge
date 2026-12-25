package warning.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import warning.validation.Constraints;

/** Counts for one dispatch call only; attempted always equals sent plus failed. */
public record DispatchResult(
        @Positive(message = Constraints.POSITIVE) long alertId,
        @NotNull DispatchOutcome outcome,
        @PositiveOrZero(message = Constraints.NOT_NEGATIVE) int attempted,
        @PositiveOrZero(message = Constraints.NOT_NEGATIVE) int sent,
        @PositiveOrZero(message = Constraints.NOT_NEGATIVE) int failed) {

    public DispatchResult(long alertId, DispatchOutcome outcome, int attempted, int sent, int failed) {
        this.alertId = alertId;
        this.outcome = outcome;
        this.attempted = attempted;
        this.sent = sent;
        this.failed = failed;
        Constraints.check(this);
    }

    public static DispatchResult processed(long alertId, int sent, int failed) {
        return new DispatchResult(alertId, DispatchOutcome.PROCESSED, sent + failed, sent, failed);
    }

    public static DispatchResult busy(long alertId) {
        return new DispatchResult(alertId, DispatchOutcome.BUSY, 0, 0, 0);
    }

    public static DispatchResult noWork(long alertId) {
        return new DispatchResult(alertId, DispatchOutcome.NO_WORK, 0, 0, 0);
    }

    // Rules that span several fields. Private, so they are not part of the DTO's surface.

    @AssertTrue(message = "attempted must equal sent plus failed")
    private boolean isAttemptedTheSumOfSentAndFailed() {
        return attempted == sent + failed;
    }

    @AssertTrue(message = "only a PROCESSED result has attempts, and it has at least one")
    private boolean isAttemptedConsistentWithOutcome() {
        return outcome == null || (outcome == DispatchOutcome.PROCESSED) == (attempted > 0);
    }
}
