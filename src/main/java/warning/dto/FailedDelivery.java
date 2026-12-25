package warning.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import warning.validation.Constraints;

/** A failed delivery as shown to operators: no destination, message or persistence fields. */
public record FailedDelivery(
        @Positive(message = Constraints.POSITIVE) long deliveryId,
        @NotNull String displayName,
        @NotNull Channel channel,
        @NotBlank String errorCode) {

    public FailedDelivery(long deliveryId, String displayName, Channel channel, String errorCode) {
        this.deliveryId = deliveryId;
        this.displayName = displayName;
        this.channel = channel;
        this.errorCode = errorCode;
        Constraints.check(this);
    }
}
