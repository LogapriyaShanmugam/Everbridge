package warning.dao;

/**
 * The three results a gateway call can have, each with the status and error code it is stored as.
 * An enum, so a status and error code that do not belong together cannot be passed to the DAO.
 */
public enum DeliveryOutcome {

    /** The gateway accepted the delivery. */
    SENT(DeliveryStatus.SENT, null),
    /** The gateway returned false. */
    REJECTED(DeliveryStatus.FAILED, "REJECTED"),
    /** The gateway threw an IOException. */
    IO_ERROR(DeliveryStatus.FAILED, "IO_ERROR");

    private final DeliveryStatus status;
    private final String errorCode;

    DeliveryOutcome(DeliveryStatus status, String errorCode) {
        this.status = status;
        this.errorCode = errorCode;
    }

    public DeliveryStatus status() {
        return status;
    }

    /** The stored error code; null for SENT, which is stored as SQL NULL. */
    public String errorCode() {
        return errorCode;
    }

    public boolean isSent() {
        return status == DeliveryStatus.SENT;
    }
}
