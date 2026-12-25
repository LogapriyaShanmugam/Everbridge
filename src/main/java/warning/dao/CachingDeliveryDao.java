package warning.dao;

import java.util.List;
import java.util.Objects;
import org.springframework.cache.Cache;
import warning.dto.ChannelSummary;
import warning.dto.FailedDelivery;

/**
 * Decorator that remembers which alert IDs exist, so repeated operations on a known alert skip
 * the existence query. Only positive answers are cached: an unknown ID may be created later.
 * Delivery data is never cached because dispatch changes it.
 *
 * The store is a Spring {@link Cache}, so size limit, eviction and expiry are decided by whoever
 * builds it (see DeliveryConfig) and this class holds no cache policy of its own.
 */
public final class CachingDeliveryDao implements DeliveryDao {

    private final DeliveryDao delegate;
    private final Cache knownAlerts;

    public CachingDeliveryDao(DeliveryDao delegate, Cache knownAlerts) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.knownAlerts = Objects.requireNonNull(knownAlerts, "knownAlerts");
    }

    /** Answers from memory for a known alert; otherwise asks the delegate and remembers a "yes". */
    @Override
    public boolean alertExists(long alertId) {
        if (knownAlerts.get(alertId) != null) {
            return true;
        }
        boolean exists = delegate.alertExists(alertId);
        if (exists) {
            knownAlerts.put(alertId, Boolean.TRUE);
        }
        return exists;
    }

    @Override
    public List<PendingDelivery> findPending(long alertId) {
        return delegate.findPending(alertId);
    }

    @Override
    public void recordOutcome(long deliveryId, DeliveryOutcome outcome) {
        delegate.recordOutcome(deliveryId, outcome);
    }

    @Override
    public List<ChannelSummary> summariseByChannel(long alertId) {
        return delegate.summariseByChannel(alertId);
    }

    @Override
    public List<FailedDelivery> findFailures(long alertId, int limit, int offset) {
        return delegate.findFailures(alertId, limit, offset);
    }
}
