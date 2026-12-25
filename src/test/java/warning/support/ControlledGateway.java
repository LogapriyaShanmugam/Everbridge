package warning.support;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongPredicate;
import warning.gateway.DeliveryGateway;

/**
 * Test gateway that can hold calls open until released. It counts calls per delivery ID and
 * tracks how many calls overlap, and otherwise answers like the simulator (5 rejects, 7 throws).
 */
public final class ControlledGateway implements DeliveryGateway {

    private static final long MAX_HOLD_SECONDS = 20;

    private final LongPredicate held;
    private final CountDownLatch gate = new CountDownLatch(1);
    private final Semaphore entered = new Semaphore(0);
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicInteger peak = new AtomicInteger();
    private final Map<Long, AtomicInteger> callsById = new ConcurrentHashMap<>();
    private final Map<Long, String> destinationsById = new ConcurrentHashMap<>();

    /** Holds every call until release() is called. */
    public static ControlledGateway holdingAll() {
        return new ControlledGateway(id -> true);
    }

    /** Holds only the calls whose delivery ID matches; the rest return at once. */
    public static ControlledGateway holding(LongPredicate held) {
        return new ControlledGateway(held);
    }

    /** Never holds a call. */
    public static ControlledGateway open() {
        return new ControlledGateway(id -> false);
    }

    private ControlledGateway(LongPredicate held) {
        this.held = held;
    }

    @Override
    public boolean send(long deliveryId, String channel, String destination, String message) throws IOException {
        callsById.computeIfAbsent(deliveryId, id -> new AtomicInteger()).incrementAndGet();
        destinationsById.put(deliveryId, channel + ":" + destination);
        int now = inFlight.incrementAndGet();
        peak.accumulateAndGet(now, Math::max);
        entered.release();
        try {
            if (held.test(deliveryId)) {
                awaitGate(deliveryId);
            }
            long lastDigit = deliveryId % 10;
            if (lastDigit == 7) {
                throw new IOException("Simulated I/O failure for delivery " + deliveryId);
            }
            return lastDigit != 5;
        } finally {
            inFlight.decrementAndGet();
        }
    }

    private void awaitGate(long deliveryId) throws InterruptedIOException {
        try {
            if (!gate.await(MAX_HOLD_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Test never released the gateway for delivery " + deliveryId);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while holding delivery " + deliveryId);
        }
    }

    /** Lets every held call, current and future, proceed. */
    public void release() {
        gate.countDown();
    }

    /** Waits, bounded, until this many further calls have entered the gateway. */
    public boolean awaitEntered(int calls, long timeout, TimeUnit unit) throws InterruptedException {
        return entered.tryAcquire(calls, timeout, unit);
    }

    public int inFlight() {
        return inFlight.get();
    }

    public int peak() {
        return peak.get();
    }

    public int totalCalls() {
        return callsById.values().stream().mapToInt(AtomicInteger::get).sum();
    }

    /** Number of gateway calls made for each delivery ID. */
    public Map<Long, Integer> callsById() {
        Map<Long, Integer> copy = new ConcurrentHashMap<>();
        callsById.forEach((id, count) -> copy.put(id, count.get()));
        return copy;
    }

    /** The "CHANNEL:destination" pair each delivery ID was last called with. */
    public Map<Long, String> destinationsById() {
        return Map.copyOf(destinationsById);
    }
}
