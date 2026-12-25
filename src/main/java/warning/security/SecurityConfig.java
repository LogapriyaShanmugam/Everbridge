package warning.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.authentication.configuration.EnableGlobalAuthentication;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;

/**
 * Method-level security: two accounts, BCrypt-hashed passwords, and @PreAuthorize rules enforced
 * by a proxy around DeliveryOperations, whoever the caller is. HTTP sign-in is in HttpSecurityConfig.
 */
@Configuration
@EnableMethodSecurity
@EnableGlobalAuthentication
public class SecurityConfig {

    public static final String OPERATOR_USERNAME = "operator";
    public static final String VIEWER_USERNAME = "viewer";

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /** Two fixed accounts; only the BCrypt hash of each configured password is kept in memory. */
    @Bean
    public UserDetailsService userDetailsService(
            PasswordEncoder passwordEncoder,
            @Value("${warning.security.operator-password:}") String operatorPassword,
            @Value("${warning.security.viewer-password:}") String viewerPassword) {
        return new InMemoryUserDetailsManager(
                User.withUsername(OPERATOR_USERNAME)
                        .password(passwordEncoder.encode(required(operatorPassword, "WARNING_OPERATOR_PASSWORD")))
                        .roles(Roles.OPERATOR)
                        .build(),
                User.withUsername(VIEWER_USERNAME)
                        .password(passwordEncoder.encode(required(viewerPassword, "WARNING_VIEWER_PASSWORD")))
                        .roles(Roles.VIEWER)
                        .build());
    }

    /** Username and password authentication against the accounts above. */
    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration configuration) throws Exception {
        return configuration.getAuthenticationManager();
    }

    private static String required(String password, String environmentVariable) {
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("No password configured: set " + environmentVariable);
        }
        return password;
    }
}
