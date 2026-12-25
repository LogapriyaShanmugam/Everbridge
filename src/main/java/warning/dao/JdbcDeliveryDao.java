package warning.dao;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.JdbcUpdateAffectedIncorrectNumberOfRowsException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;
import warning.dto.Channel;
import warning.dto.ChannelSummary;
import warning.dto.FailedDelivery;

/**
 * JdbcTemplate implementation. Each call borrows a connection and returns it before the method
 * ends; failures surface as Spring's unchecked DataAccessException, never as JDBC types.
 */
public final class JdbcDeliveryDao implements DeliveryDao {

    static final String ALERT_EXISTS_SQL = "SELECT 1 FROM alerts WHERE id = ?";

    static final String FIND_PENDING_SQL = """
            SELECT d.id,
                   d.channel,
                   CASE d.channel WHEN 'SMS' THEN r.phone WHEN 'EMAIL' THEN r.email END AS destination,
                   a.message
              FROM deliveries d
              JOIN alerts a     ON a.id = d.alert_id
              JOIN recipients r ON r.id = d.recipient_id
             WHERE d.alert_id = ?
               AND d.status = 'PENDING'
             ORDER BY d.id
            """;

    static final String RECORD_OUTCOME_SQL = """
            UPDATE deliveries
               SET status = ?,
                   error_code = ?,
                   attempt_count = attempt_count + 1
             WHERE id = ?
               AND status = 'PENDING'
            """;

    static final String SUMMARISE_SQL = """
            SELECT channel,
                   COUNT(*)                AS total,
                   SUM(status = 'PENDING') AS pending,
                   SUM(status = 'SENT')    AS sent,
                   SUM(status = 'FAILED')  AS failed
              FROM deliveries
             WHERE alert_id = ?
             GROUP BY channel
             ORDER BY channel
            """;

    static final String FIND_FAILURES_SQL = """
            SELECT d.id, r.display_name, d.channel, d.error_code
              FROM deliveries d
              JOIN recipients r ON r.id = d.recipient_id
             WHERE d.alert_id = ?
               AND d.status = 'FAILED'
             ORDER BY d.id
             LIMIT ? OFFSET ?
            """;

    private static final ResultSetExtractor<Boolean> HAS_ROW = ResultSet::next;
    private static final RowMapper<PendingDelivery> PENDING_MAPPER = (row, index) -> mapPending(row);
    private static final RowMapper<ChannelSummary> SUMMARY_MAPPER = (row, index) -> mapSummary(row);
    private static final RowMapper<FailedDelivery> FAILURE_MAPPER = (row, index) -> mapFailure(row);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public JdbcDeliveryDao(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    @Override
    public boolean alertExists(long alertId) {
        return Boolean.TRUE.equals(jdbc.query(ALERT_EXISTS_SQL, HAS_ROW, alertId));
    }

    @Override
    public List<PendingDelivery> findPending(long alertId) {
        return List.copyOf(jdbc.query(FIND_PENDING_SQL, PENDING_MAPPER, alertId));
    }

    /** Runs the update in its own short transaction, which rolls back unless exactly one row changed. */
    @Override
    public void recordOutcome(long deliveryId, DeliveryOutcome outcome) {
        Objects.requireNonNull(outcome, "outcome");
        transactions.executeWithoutResult(transaction -> {
            int changed = jdbc.update(RECORD_OUTCOME_SQL, outcome.status().name(), outcome.errorCode(), deliveryId);
            if (changed != 1) {
                // Throwing inside the callback makes the TransactionTemplate roll back.
                throw new JdbcUpdateAffectedIncorrectNumberOfRowsException(RECORD_OUTCOME_SQL, 1, changed);
            }
        });
    }

    @Override
    public List<ChannelSummary> summariseByChannel(long alertId) {
        return List.copyOf(jdbc.query(SUMMARISE_SQL, SUMMARY_MAPPER, alertId));
    }

    @Override
    public List<FailedDelivery> findFailures(long alertId, int limit, int offset) {
        return List.copyOf(jdbc.query(FIND_FAILURES_SQL, FAILURE_MAPPER, alertId, limit, offset));
    }

    private static PendingDelivery mapPending(ResultSet row) throws SQLException {
        long deliveryId = row.getLong("id");
        String destination = row.getString("destination");
        if (destination == null || destination.isBlank()) {
            throw new DataRetrievalFailureException(
                    "Delivery " + deliveryId + " has no destination for its channel");
        }
        return new PendingDelivery(deliveryId, mapChannel(row.getString("channel")), destination,
                row.getString("message"));
    }

    private static ChannelSummary mapSummary(ResultSet row) throws SQLException {
        return new ChannelSummary(
                mapChannel(row.getString("channel")),
                row.getLong("total"),
                row.getLong("pending"),
                row.getLong("sent"),
                row.getLong("failed"));
    }

    private static FailedDelivery mapFailure(ResultSet row) throws SQLException {
        return new FailedDelivery(
                row.getLong("id"),
                row.getString("display_name"),
                mapChannel(row.getString("channel")),
                row.getString("error_code"));
    }

    private static Channel mapChannel(String stored) {
        try {
            return Channel.valueOf(stored);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new DataRetrievalFailureException("Unknown channel in deliveries table: " + stored, e);
        }
    }
}
