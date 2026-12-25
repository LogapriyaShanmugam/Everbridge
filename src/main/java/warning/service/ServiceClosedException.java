package warning.service;

/**
 * An operation was called after the service was closed, which only happens while the application
 * is shutting down. An IllegalStateException, so callers that expect that type are unaffected.
 */
public class ServiceClosedException extends IllegalStateException {

    public ServiceClosedException() {
        super("The delivery service is closed");
    }
}
