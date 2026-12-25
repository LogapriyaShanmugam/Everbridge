package warning.service;

/**
 * A dispatch hit an unexpected database or worker failure. Outcomes recorded before and
 * alongside the failure are kept; the counts say how many this call recorded.
 */
public class DispatchFailedException extends RuntimeException {

    private final long alertId;
    private final int sent;
    private final int failed;

    public DispatchFailedException(long alertId, int sent, int failed, Throwable cause) {
        super("Dispatch for alert " + alertId + " failed after recording " + sent + " sent and "
                + failed + " failed deliveries", cause);
        this.alertId = alertId;
        this.sent = sent;
        this.failed = failed;
    }

    public long alertId() {
        return alertId;
    }

    public int sent() {
        return sent;
    }

    public int failed() {
        return failed;
    }
}
