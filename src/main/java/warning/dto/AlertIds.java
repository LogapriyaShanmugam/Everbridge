package warning.dto;

/** The single alert ID rule shared by every operation. */
public final class AlertIds {

    private AlertIds() {
    }

    /** Returns the ID if it is positive, otherwise throws IllegalArgumentException. */
    public static long requirePositive(long alertId) {
        if (alertId <= 0) {
            throw new IllegalArgumentException("alertId must be positive, got " + alertId);
        }
        return alertId;
    }
}
