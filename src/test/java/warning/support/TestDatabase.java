package warning.support;

import java.util.List;
import javax.sql.DataSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/** Test access to the MySQL database: rebuilds it from the db/ scripts and reads raw delivery rows. */
public final class TestDatabase {

    /** The persisted columns a dispatch may change. */
    public record StoredDelivery(String status, String errorCode, int attemptCount) {
    }

    private static final List<String> SCRIPTS = List.of("schema.sql", "seed.sql", "reporting-index.sql");

    private TestDatabase() {
    }

    /** Drops and recreates the tables, seed rows and reporting index. */
    public static void reset(DataSource dataSource) {
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator();
        for (String script : SCRIPTS) {
            populator.addScript(new FileSystemResource("db/" + script));
        }
        populator.execute(dataSource);
    }

    public static StoredDelivery delivery(DataSource dataSource, long deliveryId) {
        return new JdbcTemplate(dataSource).queryForObject(
                "SELECT status, error_code, attempt_count FROM deliveries WHERE id = ?",
                (row, index) -> new StoredDelivery(row.getString(1), row.getString(2), row.getInt(3)),
                deliveryId);
    }
}
