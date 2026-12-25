package warning.service;

/** The alert ID is valid but no such alert exists; distinct from an alert with no deliveries. */
public class AlertNotFoundException extends RuntimeException {

    private final long alertId;

    public AlertNotFoundException(long alertId) {
        super("Alert " + alertId + " does not exist");
        this.alertId = alertId;
    }

    public long alertId() {
        return alertId;
    }
}
