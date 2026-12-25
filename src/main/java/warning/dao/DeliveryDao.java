package warning.dao;

import java.util.List;
import warning.dto.ChannelSummary;
import warning.dto.FailedDelivery;

/** All persistence for alerts and deliveries; every method uses and releases its own connection. */
public interface DeliveryDao {

    /** True if an alert row with this ID exists, whether or not it has deliveries. */
    boolean alertExists(long alertId);

    /** Pending deliveries of one alert with their destination and message, ordered by delivery ID. */
    List<PendingDelivery> findPending(long alertId);

    /**
     * Moves one PENDING delivery to the outcome's status and error code and increments its attempt count in one write.
     * Throws DataAccessException, changing nothing, unless exactly one row was updated.
     */
    void recordOutcome(long deliveryId, DeliveryOutcome outcome);

    /** One row per channel present for the alert, sorted by channel ascending. */
    List<ChannelSummary> summariseByChannel(long alertId);

    /** FAILED deliveries of one alert sorted by delivery ID; empty when the offset is past the end. */
    List<FailedDelivery> findFailures(long alertId, int limit, int offset);
}
