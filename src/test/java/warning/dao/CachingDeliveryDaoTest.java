package warning.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import warning.dto.DispatchRequest;
import warning.dto.DispatchResult;
import warning.service.DeliveryService;
import warning.support.ControlledGateway;
import warning.support.InMemoryDeliveryDao;

class CachingDeliveryDaoTest {

    private static Cache unbounded() {
        return new ConcurrentMapCache("known-alerts");
    }

    @Test
    void aKnownAlertIsLookedUpOnlyOnce() {
        InMemoryDeliveryDao store = new InMemoryDeliveryDao().withAlert(101);
        CachingDeliveryDao dao = new CachingDeliveryDao(store, unbounded());

        assertTrue(dao.alertExists(101));
        assertTrue(dao.alertExists(101));
        assertTrue(dao.alertExists(101));

        assertEquals(1, store.calls());
    }

    @Test
    void anUnknownAlertIsNotCachedSoItIsSeenOnceCreated() {
        InMemoryDeliveryDao store = new InMemoryDeliveryDao();
        CachingDeliveryDao dao = new CachingDeliveryDao(store, unbounded());

        assertFalse(dao.alertExists(999));
        assertFalse(dao.alertExists(999));
        assertEquals(2, store.calls(), "a negative answer is asked again every time");

        store.withAlert(999);
        assertTrue(dao.alertExists(999));
    }

    @Test
    void aFullCacheEvictsAndStaysWithinItsLimit() {
        InMemoryDeliveryDao store = new InMemoryDeliveryDao();
        com.github.benmanes.caffeine.cache.Cache<Object, Object> entries =
                Caffeine.newBuilder().maximumSize(10).executor(Runnable::run).build();
        CachingDeliveryDao dao = new CachingDeliveryDao(store, new CaffeineCache("known-alerts", entries));

        for (long alertId = 1; alertId <= 50; alertId++) {
            store.withAlert(alertId);
            assertTrue(dao.alertExists(alertId));
        }
        entries.cleanUp();

        assertTrue(entries.estimatedSize() <= 10, "size was " + entries.estimatedSize());
        assertTrue(dao.alertExists(1), "an evicted alert is simply looked up again");
        assertTrue(dao.alertExists(50));
    }

    @Test
    void anEntryIsLookedUpAgainAfterItExpires() {
        AtomicLong nanos = new AtomicLong();
        InMemoryDeliveryDao store = new InMemoryDeliveryDao().withAlert(101);
        CachingDeliveryDao dao = new CachingDeliveryDao(store, new CaffeineCache("known-alerts",
                Caffeine.newBuilder().expireAfterWrite(Duration.ofMinutes(10)).ticker(nanos::get).build()));

        dao.alertExists(101);
        nanos.addAndGet(Duration.ofMinutes(9).toNanos());
        dao.alertExists(101);
        assertEquals(1, store.calls(), "still cached inside the time to live");

        nanos.addAndGet(Duration.ofMinutes(2).toNanos());
        dao.alertExists(101);
        assertEquals(2, store.calls(), "asked again once the entry has expired");
    }

    @Test
    void bothCollaboratorsAreRequired() {
        assertThrows(NullPointerException.class, () -> new CachingDeliveryDao(null, unbounded()));
        assertThrows(NullPointerException.class, () -> new CachingDeliveryDao(new InMemoryDeliveryDao(), null));
    }

    @Test
    void deliveryDataIsAlwaysReadFresh() {
        InMemoryDeliveryDao store = new InMemoryDeliveryDao().withAlert(101, 1003, 1004);
        CachingDeliveryDao dao = new CachingDeliveryDao(store, unbounded());

        assertEquals(2, dao.findPending(101).size());
        dao.recordOutcome(1003, DeliveryOutcome.SENT);
        assertEquals(1, dao.findPending(101).size());
        assertEquals(1, dao.summariseByChannel(101).get(0).pending()
                + dao.summariseByChannel(101).get(1).pending());
    }

    @Test
    void theServiceWorksUnchangedBehindTheCache() {
        InMemoryDeliveryDao store = new InMemoryDeliveryDao().withAlert(101, 1003, 1005);
        try (DeliveryService service = new DeliveryService(new CachingDeliveryDao(store, unbounded()),
                ControlledGateway.open())) {
            assertEquals(DispatchResult.processed(101, 1, 1), service.dispatch(new DispatchRequest(101)));
            assertEquals(DispatchResult.noWork(101), service.dispatch(new DispatchRequest(101)));
        }
    }
}
