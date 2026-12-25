package warning.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cache.Cache;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import warning.dao.CachingDeliveryDao;
import warning.dao.DeliveryDao;
import warning.dao.JdbcDeliveryDao;
import warning.gateway.DeliveryGateway;
import warning.gateway.SimulatedGateway;
import warning.service.DeliveryOperations;
import warning.service.DeliveryService;

/** Wires the gateway, the DAO chain and the single shared service instance. */
@Configuration
@EnableConfigurationProperties({DispatchProperties.class, AlertCacheProperties.class})
public class DeliveryConfig {

    public static final String KNOWN_ALERTS_CACHE = "known-alerts";

    @Bean
    @ConditionalOnMissingBean(DeliveryGateway.class)
    public DeliveryGateway deliveryGateway() {
        return new SimulatedGateway();
    }

    @Bean
    public JdbcDeliveryDao jdbcDeliveryDao(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate) {
        return new JdbcDeliveryDao(jdbcTemplate, transactionTemplate);
    }

    /**
     * Known alert IDs. Bounded, so Caffeine evicts the IDs least likely to be used again when it is full, and
     * entries expire, so an alert removed outside the application is not remembered for ever.
     */
    @Bean
    public Cache knownAlertsCache(AlertCacheProperties properties) {
        return new CaffeineCache(KNOWN_ALERTS_CACHE, Caffeine.newBuilder()
                .maximumSize(properties.maxEntries())
                .expireAfterWrite(properties.timeToLive())
                .build());
    }

    /** The DAO everything else uses: the JDBC DAO behind the alert-existence cache. */
    @Bean
    @Primary
    public DeliveryDao deliveryDao(JdbcDeliveryDao jdbcDeliveryDao, Cache knownAlertsCache) {
        return new CachingDeliveryDao(jdbcDeliveryDao, knownAlertsCache);
    }

    /**
     * One instance for the whole JVM; Spring calls close() on shutdown, before the pool is closed.
     * Declared as the interface because that is the only type the security proxy can be injected as.
     */
    @Bean(destroyMethod = "close")
    public DeliveryOperations deliveryService(
            DeliveryDao deliveryDao, DeliveryGateway deliveryGateway, DispatchProperties properties) {
        return new DeliveryService(deliveryDao, deliveryGateway,
                properties.maxConcurrentCalls(), properties.shutdownTimeout());
    }
}
