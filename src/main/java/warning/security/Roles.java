package warning.security;

/** Role names used by the method-security rules on DeliveryOperations. */
public final class Roles {

    /** May dispatch and read reports. */
    public static final String OPERATOR = "OPERATOR";
    /** May only read reports. */
    public static final String VIEWER = "VIEWER";

    /** Method-security expression: operators only. */
    public static final String MAY_DISPATCH = "hasRole('" + OPERATOR + "')";
    /** Method-security expression: operators and viewers. */
    public static final String MAY_READ = "hasAnyRole('" + OPERATOR + "', '" + VIEWER + "')";

    private Roles() {
    }
}
