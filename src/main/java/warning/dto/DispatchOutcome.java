package warning.dto;

/** What a single dispatch call did. */
public enum DispatchOutcome {
    /** A non-empty batch was attempted, whatever the individual results. */
    PROCESSED,
    /** Another dispatch for the same alert was active; nothing was attempted. */
    BUSY,
    /** The alert had no pending deliveries. */
    NO_WORK
}
