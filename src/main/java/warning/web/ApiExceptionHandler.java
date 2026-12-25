package warning.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import warning.service.AlertNotFoundException;
import warning.service.DispatchFailedException;
import warning.service.ServiceClosedException;

/**
 * Turns the service's exceptions into HTTP answers. Sign-in and role failures are not handled
 * here: they pass through to Spring Security, which answers 401 or 403. Any other exception is
 * left to Spring Boot's default 500, so a programming error is never reported as an outage.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    static final String DATABASE_UNAVAILABLE = "The database is unavailable; try again later";
    static final String SHUTTING_DOWN = "The service is shutting down; try again later";

    /** A value the DTOs refuse: a non-positive alert ID, a limit outside 1 to 50, a negative offset. */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> invalidInput(IllegalArgumentException e) {
        return answer(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    /** A value that is not a number at all, such as /alerts/abc/summary. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> notANumber(MethodArgumentTypeMismatchException e) {
        return answer(HttpStatus.BAD_REQUEST, e.getName() + " must be a whole number");
    }

    @ExceptionHandler(AlertNotFoundException.class)
    public ResponseEntity<ApiError> unknownAlert(AlertNotFoundException e) {
        return answer(HttpStatus.NOT_FOUND, e.getMessage());
    }

    /**
     * The message carries the counts recorded before the failure; the cause goes to the log only.
     * 503 if the database went away part-way through the batch, otherwise 500.
     */
    @ExceptionHandler(DispatchFailedException.class)
    public ResponseEntity<ApiError> dispatchFailed(DispatchFailedException e) {
        log.error("Dispatch for alert {} failed", e.alertId(), e);
        if (causedByDatabaseOutage(e)) {
            return answer(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage() + ": the database is unavailable");
        }
        return answer(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage());
    }

    /**
     * The database cannot be reached, or timed out: no connection, a lost connection, a lock or
     * query timeout. Other database errors (bad SQL, a broken constraint) are bugs and stay 500.
     * The fixed message keeps host names and SQL out of the answer.
     */
    @ExceptionHandler({DataAccessResourceFailureException.class, TransientDataAccessException.class,
            CannotCreateTransactionException.class})
    public ResponseEntity<ApiError> databaseUnavailable(RuntimeException e) {
        log.error("The database is unavailable", e);
        return answer(HttpStatus.SERVICE_UNAVAILABLE, DATABASE_UNAVAILABLE);
    }

    /** A request that arrived after the service was closed, during shutdown. */
    @ExceptionHandler(ServiceClosedException.class)
    public ResponseEntity<ApiError> serviceClosed(ServiceClosedException e) {
        log.warn("Request refused: the delivery service is closed");
        return answer(HttpStatus.SERVICE_UNAVAILABLE, SHUTTING_DOWN);
    }

    private static boolean causedByDatabaseOutage(Throwable failure) {
        for (Throwable cause = failure.getCause(); cause != null; cause = cause.getCause()) {
            if (isDatabaseOutage(cause)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDatabaseOutage(Throwable failure) {
        return failure instanceof DataAccessResourceFailureException
                || failure instanceof TransientDataAccessException
                || failure instanceof CannotCreateTransactionException;
    }

    private static ResponseEntity<ApiError> answer(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(new ApiError(status.value(), status.getReasonPhrase(), message));
    }
}
