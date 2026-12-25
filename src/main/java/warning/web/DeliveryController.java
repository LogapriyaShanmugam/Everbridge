package warning.web;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import warning.dto.ChannelSummary;
import warning.dto.DispatchRequest;
import warning.dto.DispatchResult;
import warning.dto.FailedDelivery;
import warning.dto.FailurePage;
import warning.service.DeliveryOperations;

/**
 * The three operations over HTTP. It only translates: URL values become request DTOs, the secured
 * service does the work, and the returned DTOs are written as JSON. BUSY and NO_WORK are ordinary
 * results, so they answer 200 like PROCESSED; errors are mapped in ApiExceptionHandler.
 */
@RestController
@RequestMapping("/alerts/{alertId}")
public class DeliveryController {

    private static final String DEFAULT_LIMIT = "" + FailurePage.MAX_LIMIT;

    private final DeliveryOperations deliveries;

    public DeliveryController(DeliveryOperations deliveries) {
        this.deliveries = deliveries;
    }

    /** Sends the alert's pending deliveries; POST because it changes data and must not be repeated blindly. */
    @PostMapping("/dispatch")
    public DispatchResult dispatch(@PathVariable long alertId) {
        return deliveries.dispatch(new DispatchRequest(alertId));
    }

    @GetMapping("/summary")
    public List<ChannelSummary> summary(@PathVariable long alertId) {
        return deliveries.summary(alertId);
    }

    /** One page of failures; without parameters, the first page at the largest allowed size. */
    @GetMapping("/failures")
    public List<FailedDelivery> failures(@PathVariable long alertId,
                                         @RequestParam(defaultValue = DEFAULT_LIMIT) int limit,
                                         @RequestParam(defaultValue = "0") int offset) {
        return deliveries.failures(new FailurePage(alertId, limit, offset));
    }
}
