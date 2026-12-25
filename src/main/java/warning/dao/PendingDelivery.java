package warning.dao;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import warning.dto.Channel;
import warning.validation.Constraints;

/** Internal work item: everything a worker needs for one gateway call. Never returned to callers. */
public record PendingDelivery(
        @Positive(message = Constraints.POSITIVE) long deliveryId,
        @NotNull Channel channel,
        @NotBlank String destination,
        @NotNull String message) {

    public PendingDelivery(long deliveryId, Channel channel, String destination, String message) {
        this.deliveryId = deliveryId;
        this.channel = channel;
        this.destination = destination;
        this.message = message;
        Constraints.check(this);
    }
}
