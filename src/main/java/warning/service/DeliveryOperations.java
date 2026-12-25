package warning.service;

import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import warning.dto.ChannelSummary;
import warning.dto.DispatchRequest;
import warning.dto.DispatchResult;
import warning.dto.FailedDelivery;
import warning.dto.FailurePage;
import warning.security.Roles;

/**
 * The three operations and who may call them. Authorisation is checked on the caller's thread
 * before the method runs: an operator may dispatch, an operator or viewer may read the reports.
 */
public interface DeliveryOperations {

    @PreAuthorize(Roles.MAY_DISPATCH)
    DispatchResult dispatch(DispatchRequest request);

    @PreAuthorize(Roles.MAY_READ)
    List<ChannelSummary> summary(long alertId);

    @PreAuthorize(Roles.MAY_READ)
    List<FailedDelivery> failures(FailurePage request);
}
