package fu.hl.g64.motorflow.support;

import fu.hl.g64.motorflow.sales.helper.WaitingOrderReadiness;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Base for tests that run the whole application against a real PostgreSQL. The database is
 * started once per test run from Maven-downloaded binaries, so Docker is not needed.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({TestClockConfig.class, QueryCounter.class, SqlCountingDataSource.class})
public abstract class IntegrationTest {

    public static final Instant START = Instant.parse("2026-10-13T01:00:00Z");

    private static final EmbeddedPostgres POSTGRES = startPostgres();

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected MutableClock clock;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    protected WaitingOrderReadiness waitingOrderReadiness;

    /**
     * Test fixture for the receiving tasks (lecturer feedback 12/11): gives {@code assigneeId} the SUPPLIER_RECEIVING
     * task of a purchase order or the TRANSFER_RECEIVING task of a transfer order, replacing an open one, without the
     * assignment rules (a store in the tests often has a single Branch Manager, who could not take it through the API).
     */
    protected void holdReceiving(String taskType, long documentId, long assigneeId, long assignedBy) {
        String column = "SUPPLIER_RECEIVING".equals(taskType) ? "purchase_order_id" : "transfer_order_id";
        long storeId = "SUPPLIER_RECEIVING".equals(taskType)
                ? jdbc.queryForObject("SELECT store_id FROM purchase_order WHERE id = ?", Long.class, documentId)
                : jdbc.queryForObject("SELECT dest_store_id FROM transfer_order WHERE id = ?", Long.class, documentId);
        jdbc.update("UPDATE warehouse_task SET status = 'CANCELLED' WHERE task_type = ? AND " + column + " = ? "
                + "AND status IN ('ASSIGNED', 'RESULT_SUBMITTED')", taskType, documentId);
        jdbc.update("INSERT INTO warehouse_task (task_type, " + column + ", store_id, assigned_to, assigned_by, "
                + "assigned_at) VALUES (?, ?, ?, ?, ?, ?)", taskType, documentId, storeId, assigneeId, assignedBy,
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now(clock)));
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "");
    }

    /**
     * Runs {@code update} in a transaction of its own and keeps it open, starts {@code request} on another thread,
     * waits until the request is blocked on that transaction's row lock, then commits. This puts the request in the
     * middle of a concurrent change every time, without depending on timing. Returns what the request returned.
     */
    protected <T> T whileAnotherTransactionHoldsTheRow(String update, Callable<T> request, Object... args)
            throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection other = jdbc.getDataSource().getConnection()) {
            other.setAutoCommit(false);
            try (PreparedStatement statement = other.prepareStatement(update)) {
                for (int i = 0; i < args.length; i++) {
                    statement.setObject(i + 1, args[i]);
                }
                statement.executeUpdate();
            }
            Future<T> result = pool.submit(request);
            awaitARequestBlockedOnALock();
            other.commit();
            return result.get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    private void awaitARequestBlockedOnALock() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Long.class) == 0) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("The request never waited for the row lock");
            }
            Thread.sleep(20);
        }
    }

    /**
     * Empties every table, writes back the household tax rules of migration V35 and puts the clock back to
     * {@link #START}.
     */
    protected void resetDatabaseAndClock() {
        waitingOrderReadiness.awaitIdle();
        jdbc.execute("TRUNCATE audit_log, auth_session, notification, warehouse_task, inventory_period, "
                + "goods_receipt_note, purchase_order, supplier, stock_balance, pricing_policy, product_oem_code, "
                + "product_image, product_vehicle_model, vehicle_model, product, part_category, user_account, store "
                + "RESTART IDENTITY CASCADE");
        // tax_rule_set refers to user_account, so the CASCADE above empties it too; V35 always leaves this set.
        jdbc.update("INSERT INTO tax_rule_set (effective_from, vat_rate, pit_prepay_rate, exempt_limit, "
                + "monthly_filing_limit, note, set_at) VALUES (DATE '2026-01-01', 1.00, 0.50, 1000000000, 50000000000, "
                + "'Quy định năm 2026 (khởi tạo)', now())");
        jdbc.update("INSERT INTO tax_pit_band (rule_set_id, revenue_above, rate) SELECT id, b.revenue_above, b.rate "
                + "FROM tax_rule_set CROSS JOIN (VALUES (1000000000, 15.00), (3000000000, 17.00), (50000000000, 20.00)) "
                + "AS b(revenue_above, rate)");
        clearCaches();
        clock.set(START);
    }

    private static EmbeddedPostgres startPostgres() {
        try {
            return EmbeddedPostgres.builder()
                    // upper()/lower() must know Vietnamese letters on every machine, as on the server's postgres image;
                    // initdb otherwise takes the machine's locale, and under C/POSIX "CỬA" and "Cửa" stay different.
                    .setLocaleConfig("locale-provider", "builtin")
                    .setLocaleConfig("builtin-locale", "C.UTF-8")
                    .start();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not start embedded PostgreSQL", e);
        }
    }

    /** Tests write reference data with SQL, which the application cache cannot see: clear it after such writes. */
    protected void clearCaches() {
        cacheManager.getCacheNames().forEach(name -> cacheManager.getCache(name).clear());
    }
}
