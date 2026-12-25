package warning.gateway;

import java.io.IOException;

/** Sends one delivery to one destination; false means the gateway rejected it. */
public interface DeliveryGateway {

    boolean send(long deliveryId, String channel, String destination, String message) throws IOException;
}
