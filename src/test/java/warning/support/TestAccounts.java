package warning.support;

/** Account passwords the Spring tests start the application with. */
public final class TestAccounts {

    public static final String OPERATOR_PASSWORD = "test-operator-password";
    public static final String VIEWER_PASSWORD = "test-viewer-password";

    public static final String OPERATOR_PASSWORD_PROPERTY =
            "warning.security.operator-password=" + OPERATOR_PASSWORD;
    public static final String VIEWER_PASSWORD_PROPERTY =
            "warning.security.viewer-password=" + VIEWER_PASSWORD;

    private TestAccounts() {
    }
}
