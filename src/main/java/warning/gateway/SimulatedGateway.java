package warning.gateway;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.time.Duration;

/** Local simulator: IDs ending in 5 are rejected, IDs ending in 7 throw, all others succeed. */
public final class SimulatedGateway implements DeliveryGateway {

    private final long latencyMillis;

    public SimulatedGateway() {
        this(Duration.ofMillis(50));
    }

    public SimulatedGateway(Duration latency) {
        this.latencyMillis = latency.toMillis();
    }

    @Override
    public boolean send(long deliveryId, String channel, String destination, String message) throws IOException {
        pause(deliveryId);
        long lastDigit = deliveryId % 10;
        if (lastDigit == 7) {
            throw new IOException("Simulated I/O failure for delivery " + deliveryId);
        }
        return lastDigit != 5;
    }

    /** Simulates network latency; an interrupt surfaces as InterruptedIOException, not a delivery failure. */
    private void pause(long deliveryId) throws InterruptedIOException {
        if (latencyMillis <= 0) {
            return;
        }
        try {
            Thread.sleep(latencyMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while sending delivery " + deliveryId);
        }
    }
}
