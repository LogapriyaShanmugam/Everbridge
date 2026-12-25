package warning.web;

/** The JSON body of an error answer: the HTTP status, its standard name and what went wrong. */
public record ApiError(int status, String error, String message) {
}
