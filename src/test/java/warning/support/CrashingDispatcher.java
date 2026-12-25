package warning.support;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import warning.dao.JdbcDeliveryDao;
import warning.dto.DispatchRequest;
import warning.service.DeliveryService;

/**
 * Runs as its own process: dispatches alert 101 one delivery at a time and kills the JVM once the
 * gateway has accepted delivery 1006, before its result can be saved.
 */
public final class CrashingDispatcher {

    public static final int EXIT_CODE = 42;
    public static final long LAST_SENT = 1006;

    private CrashingDispatcher() {
    }

    public static void main(String[] args) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                System.getenv("CRASH_DB_URL"), System.getenv("CRASH_DB_USER"), System.getenv("CRASH_DB_PASSWORD"));
        JdbcDeliveryDao dao = new JdbcDeliveryDao(new JdbcTemplate(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        ControlledGateway simulator = ControlledGateway.open();
        new DeliveryService(dao, (id, channel, destination, message) -> {
            boolean accepted = simulator.send(id, channel, destination, message);
            if (id == LAST_SENT) {
                Runtime.getRuntime().halt(EXIT_CODE); // no finally blocks, no shutdown hooks
            }
            return accepted;
        }, 1).dispatch(new DispatchRequest(101));
    }
}
