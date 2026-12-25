package warning.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class PropertiesTest {

    @Test
    void theWorkerLimitMustBeAtLeastOne() {
        assertDoesNotThrow(() -> new DispatchProperties(1, Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> new DispatchProperties(0, Duration.ofSeconds(30)));
        assertThrows(IllegalArgumentException.class, () -> new DispatchProperties(4, Duration.ofSeconds(-1)));
    }

    @Test
    void theCacheSettingsMustNotBeNegative() {
        assertDoesNotThrow(() -> new AlertCacheProperties(0, Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> new AlertCacheProperties(-1, Duration.ofMinutes(10)));
        assertThrows(IllegalArgumentException.class, () -> new AlertCacheProperties(10, Duration.ofMinutes(-1)));
    }
}
