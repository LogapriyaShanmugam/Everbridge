package warning.support;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.IncorrectUpdateSemanticsDataAccessException;
import warning.dao.DeliveryDao;
import warning.dao.DeliveryOutcome;
import warning.dao.DeliveryStatus;
import warning.dao.PendingDelivery;
import warning.dto.Channel;
import warning.dto.ChannelSummary;
import warning.dto.FailedDelivery;

/** Thread-safe fake DAO so the concurrency tests need no database. */
public final class InMemoryDeliveryDao implements DeliveryDao {

    private record Row(long alertId, PendingDelivery delivery) {
    }

    private final Set<Long> alerts = ConcurrentHashMap.newKeySet();
    private final Map<Long, Row> rows = new ConcurrentHashMap<>();
    private final Map<Long, DeliveryStatus> statuses = new ConcurrentHashMap<>();
    private final Map<Long, String> errorCodes = new ConcurrentHashMap<>();
    private final Set<Long> failingWrites = ConcurrentHashMap.newKeySet();
    private final AtomicInteger calls = new AtomicInteger();

    /** Adds an alert with one pending delivery per ID, alternating SMS and EMAIL. */
    public InMemoryDeliveryDao withAlert(long alertId, long... pendingDeliveryIds) {
        alerts.add(alertId);
        for (long id : pendingDeliveryIds) {
            Channel channel = id % 2 == 0 ? Channel.EMAIL : Channel.SMS;
            String destination = channel == Channel.SMS ? "+1-555-01" + id % 100 : "user" + id + "@example.org";
            rows.put(id, new Row(alertId, new PendingDelivery(id, channel, destination, "message " + alertId)));
            statuses.put(id, DeliveryStatus.PENDING);
        }
        return this;
    }

    /** Makes recordOutcome throw for this delivery until cleared. */
    public void failWritesFor(long deliveryId) {
        failingWrites.add(deliveryId);
    }

    public void clearWriteFailures() {
        failingWrites.clear();
    }

    public DeliveryStatus statusOf(long deliveryId) {
        return statuses.get(deliveryId);
    }

    public String errorCodeOf(long deliveryId) {
        return errorCodes.get(deliveryId);
    }

    /** How many DAO methods have been called, to prove validation happens before any query. */
    public int calls() {
        return calls.get();
    }

    @Override
    public boolean alertExists(long alertId) {
        calls.incrementAndGet();
        return alerts.contains(alertId);
    }

    @Override
    public List<PendingDelivery> findPending(long alertId) {
        calls.incrementAndGet();
        return rows.values().stream()
                .filter(row -> row.alertId() == alertId)
                .map(Row::delivery)
                .filter(delivery -> statuses.get(delivery.deliveryId()) == DeliveryStatus.PENDING)
                .sorted(Comparator.comparingLong(PendingDelivery::deliveryId))
                .toList();
    }

    @Override
    public void recordOutcome(long deliveryId, DeliveryOutcome outcome) {
        calls.incrementAndGet();
        if (failingWrites.contains(deliveryId)) {
            throw new DataAccessResourceFailureException("Simulated database failure for delivery " + deliveryId);
        }
        if (!statuses.replace(deliveryId, DeliveryStatus.PENDING, outcome.status())) {
            throw new IncorrectUpdateSemanticsDataAccessException("Delivery " + deliveryId + " is not PENDING");
        }
        if (outcome.errorCode() != null) {
            errorCodes.put(deliveryId, outcome.errorCode());
        }
    }

    @Override
    public List<ChannelSummary> summariseByChannel(long alertId) {
        calls.incrementAndGet();
        List<ChannelSummary> summaries = new ArrayList<>();
        for (Channel channel : Channel.values()) {
            List<DeliveryStatus> found = rows.values().stream()
                    .filter(row -> row.alertId() == alertId && row.delivery().channel() == channel)
                    .map(row -> statuses.get(row.delivery().deliveryId()))
                    .toList();
            if (!found.isEmpty()) {
                summaries.add(new ChannelSummary(channel, found.size(),
                        count(found, DeliveryStatus.PENDING),
                        count(found, DeliveryStatus.SENT),
                        count(found, DeliveryStatus.FAILED)));
            }
        }
        return summaries;
    }

    @Override
    public List<FailedDelivery> findFailures(long alertId, int limit, int offset) {
        calls.incrementAndGet();
        return rows.values().stream()
                .filter(row -> row.alertId() == alertId)
                .map(Row::delivery)
                .filter(delivery -> statuses.get(delivery.deliveryId()) == DeliveryStatus.FAILED)
                .sorted(Comparator.comparingLong(PendingDelivery::deliveryId))
                .skip(offset)
                .limit(limit)
                .map(delivery -> new FailedDelivery(delivery.deliveryId(), "Recipient " + delivery.deliveryId(),
                        delivery.channel(), errorCodes.get(delivery.deliveryId())))
                .toList();
    }

    private static long count(List<DeliveryStatus> statuses, DeliveryStatus wanted) {
        return statuses.stream().filter(status -> status == wanted).count();
    }
}
