package fu.hl.g64.motorflow.sales.repository;

import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * E-invoice export (PM 08/12): what the export reads of many orders at once, one query per kind (no query per order),
 * and the walk-in batch written in SQL.
 */
@Repository
@RequiredArgsConstructor
public class EInvoiceQueries {

    /**
     * The quantity of line {@code l} delivered after the order's applied corrections, as {@code DocumentCorrections}
     * counts it: a correction putting units back to stock (+) means fewer were delivered.
     */
    private static final String NET_QUANTITY = """
            coalesce(l.delivered_qty, 0) - coalesce((
                SELECT sum(m.quantity_change) FROM stock_movement m
                JOIN adjustment_request q ON q.id = m.adjustment_request_id
                WHERE q.sales_order_id = l.sales_order_id AND q.adjustment_type = 'DOCUMENT_CORRECTION'
                  AND q.status = 'APPLIED' AND m.product_id = l.product_id), 0)""";

    /** A correction of order {@code o} waits for approval or application (as {@code findOpenCorrections}). */
    private static final String OPEN_CORRECTION = """
            EXISTS (SELECT 1 FROM adjustment_request q
                    WHERE q.sales_order_id = o.id AND q.adjustment_type = 'DOCUMENT_CORRECTION'
                      AND q.status IN ('PENDING', 'APPROVED'))""";

    private final NamedParameterJdbcTemplate jdbc;

    /** A line of an order with the quantity delivered after the applied corrections, which may be 0 or less. */
    public record LineRow(long productId, String sku, String partName, String unit, long quantity, long unitPrice) {
    }

    /** Whether a correction waits, and when the last one was applied (null if none was). */
    public record CorrectionRow(boolean open, LocalDateTime lastAppliedAt) {
    }

    /** A ticked order a batch left out: already exported, or else whether a correction waits on it. */
    public record LeftOutRow(long orderId, LocalDateTime completedAt, boolean exported, boolean openCorrection) {
    }

    /** The lines of each order, in line order. */
    public Map<Long, List<LineRow>> lines(Collection<Long> orderIds) {
        Map<Long, List<LineRow>> lines = new LinkedHashMap<>();
        if (orderIds.isEmpty()) {
            return lines;
        }
        jdbc.query("""
                SELECT l.sales_order_id, l.product_id, p.sku, p.part_name, p.base_unit,
                       coalesce(l.actual_unit_price, 0) AS unit_price, %s AS quantity
                FROM sales_order_line l
                JOIN product p ON p.id = l.product_id
                WHERE l.sales_order_id IN (:ids)
                ORDER BY l.sales_order_id, l.line_no""".formatted(NET_QUANTITY), ids(orderIds),
                (RowCallbackHandler) rs -> lines.computeIfAbsent(rs.getLong("sales_order_id"), id -> new ArrayList<>())
                        .add(new LineRow(rs.getLong("product_id"), rs.getString("sku"), rs.getString("part_name"),
                                rs.getString("base_unit"), rs.getLong("quantity"), rs.getLong("unit_price"))));
        return lines;
    }

    /** Of each order, whether a correction waits and when the last one was applied. */
    public Map<Long, CorrectionRow> corrections(Collection<Long> orderIds) {
        Map<Long, CorrectionRow> corrections = new HashMap<>();
        if (orderIds.isEmpty()) {
            return corrections;
        }
        jdbc.query("""
                SELECT o.id, %s AS open_correction,
                       (SELECT max(q.applied_at) FROM adjustment_request q
                        WHERE q.sales_order_id = o.id AND q.adjustment_type = 'DOCUMENT_CORRECTION'
                          AND q.status = 'APPLIED') AS last_applied_at
                FROM sales_order o
                WHERE o.id IN (:ids)""".formatted(OPEN_CORRECTION), ids(orderIds),
                (RowCallbackHandler) rs -> corrections.put(rs.getLong("id"), new CorrectionRow(
                        rs.getBoolean("open_correction"), time(rs.getTimestamp("last_applied_at")))));
        return corrections;
    }

    /**
     * How each order was paid: the methods of its verified payments and, when it took a deposit, of the verified
     * deposits of the order and of the waiting order it was split from; a row counts only while its amount after the
     * applied corrections is above 0. Refunds and debt payments do not count. An order paid nothing is missing.
     */
    public Map<Long, Set<PaymentMethod>> paymentMethods(Collection<Long> orderIds) {
        Map<Long, Set<PaymentMethod>> methods = new HashMap<>();
        if (orderIds.isEmpty()) {
            return methods;
        }
        jdbc.query("""
                SELECT DISTINCT o.id, p.payment_method
                FROM sales_order o
                JOIN payment p ON p.status = 'VERIFIED'
                 AND ((p.sales_order_id = o.id AND p.payment_type = 'ORDER_PAYMENT')
                      OR (o.deposit_applied_amount > 0 AND p.payment_type = 'DEPOSIT'
                          AND (p.sales_order_id = o.id OR p.sales_order_id = o.split_from_order_id)))
                WHERE o.id IN (:ids)
                  AND p.amount + coalesce((SELECT sum(a.amount_change) FROM adjustment_amount_line a
                                           JOIN adjustment_request q ON q.id = a.adjustment_request_id
                                           WHERE a.payment_id = p.id AND q.status = 'APPLIED'), 0) > 0""",
                ids(orderIds), (RowCallbackHandler) rs -> methods.computeIfAbsent(rs.getLong("id"),
                        id -> EnumSet.noneOf(PaymentMethod.class))
                        .add(PaymentMethod.valueOf(rs.getString("payment_method"))));
        return methods;
    }

    /** When each order that left a walk-in batch moved to an invoice with the buyer's tax code. */
    public Map<Long, LocalDateTime> movedFromBatchAt(Collection<Long> orderIds, String entity, String action,
                                                     String cause) {
        Map<Long, LocalDateTime> moved = new HashMap<>();
        if (orderIds.isEmpty()) {
            return moved;
        }
        jdbc.query("""
                SELECT entity_id, min(occurred_at) AS moved_at FROM audit_log
                WHERE entity_type = :entity AND action = :action AND entity_id IN (:ids)
                  AND new_data -> 'causes' @> CAST(:cause AS JSONB)
                GROUP BY entity_id""", ids(orderIds).addValue("entity", entity).addValue("action", action)
                        .addValue("cause", "[\"" + cause + "\"]"),
                (RowCallbackHandler) rs -> moved.put(rs.getLong("entity_id"), time(rs.getTimestamp("moved_at"))));
        return moved;
    }

    /**
     * Puts into the batch the {@code chosen} orders that are completed orders of the store and days [{@code from},
     * {@code to}) not exported yet, with no correction waiting and something left to invoice; they count as exported
     * once, by {@code user} at {@code now}. The ids of the orders taken.
     * <p>
     * The orders not exported are locked first, in id order, as exporting one order and submitting a correction lock
     * it ({@code DocumentCorrections.lockSource}); the conditions are then read by a new statement, which sees what
     * those committed while we waited. Read in the same statement as the lock, a correction submitted meanwhile would
     * not be seen and its order would go into the batch. An order another batch took meanwhile is no longer
     * unexported once its lock is released, so it is skipped.
     */
    public List<Long> batch(long batchId, long storeId, LocalDateTime from, LocalDateTime to, Collection<Long> chosen,
                            long user, LocalDateTime now) {
        MapSqlParameterSource params = new MapSqlParameterSource("batch", batchId).addValue("user", user)
                .addValue("now", now).addValue("store", storeId).addValue("from", from).addValue("to", to)
                .addValue("chosen", chosen);
        List<Long> unexported = jdbc.queryForList("""
                SELECT o.id FROM sales_order o
                WHERE o.id IN (:chosen) AND o.store_id = :store AND o.status = 'COMPLETED'
                  AND o.einvoice_buyer_type IS NULL AND o.completed_at >= :from AND o.completed_at < :to
                ORDER BY o.id
                FOR UPDATE""", params, Long.class);
        if (unexported.isEmpty()) {
            return List.of();
        }
        return jdbc.queryForList("""
                UPDATE sales_order o
                   SET einvoice_buyer_type = 'CONSUMER', einvoice_batch_id = :batch, einvoice_exported_by = :user,
                       einvoice_exported_at = :now, einvoice_export_count = 1, updated_at = :now
                 WHERE o.id IN (:ids) AND o.einvoice_buyer_type IS NULL
                   AND NOT %s
                   AND EXISTS (SELECT 1 FROM sales_order_line l WHERE l.sales_order_id = o.id AND %s > 0)
                RETURNING o.id""".formatted(OPEN_CORRECTION, NET_QUANTITY), params.addValue("ids", unexported),
                Long.class);
    }

    /** One history row per order of the batch, with the batch's id. */
    public void recordBatched(long batchId, String entity, String action, long user, LocalDateTime now) {
        jdbc.update("""
                INSERT INTO audit_log (entity_type, entity_id, action, actor_id, occurred_at, new_data)
                SELECT :entity, o.id, :action, :user, :now, jsonb_build_object('einvoice_batch_id', o.einvoice_batch_id)
                FROM sales_order o
                WHERE o.einvoice_batch_id = :batch AND o.einvoice_buyer_type = 'CONSUMER'
                ORDER BY o.id""", new MapSqlParameterSource("batch", batchId).addValue("entity", entity)
                .addValue("action", action).addValue("user", user).addValue("now", now));
    }

    /**
     * The {@code chosen} orders that are completed orders of the store and days [{@code from}, {@code to}) and that
     * batch {@code batchId} did not take, oldest first: exported before (by another batch or with a tax code), or still
     * not exported because a correction waits or nothing is left.
     */
    public List<LeftOutRow> leftOut(long batchId, long storeId, LocalDateTime from, LocalDateTime to,
                                    Collection<Long> chosen) {
        return jdbc.query("""
                SELECT o.id, o.completed_at, o.einvoice_buyer_type IS NOT NULL AS exported, %s AS open_correction
                FROM sales_order o
                WHERE o.id IN (:chosen) AND o.store_id = :store AND o.status = 'COMPLETED'
                  AND o.completed_at >= :from AND o.completed_at < :to
                  AND o.einvoice_batch_id IS DISTINCT FROM :batch
                ORDER BY o.completed_at, o.id""".formatted(OPEN_CORRECTION),
                new MapSqlParameterSource("batch", batchId).addValue("store", storeId).addValue("from", from)
                        .addValue("to", to).addValue("chosen", chosen),
                (rs, row) -> new LeftOutRow(rs.getLong("id"), time(rs.getTimestamp("completed_at")),
                        rs.getBoolean("exported"), rs.getBoolean("open_correction")));
    }

    private static MapSqlParameterSource ids(Collection<Long> orderIds) {
        return new MapSqlParameterSource("ids", orderIds);
    }

    private static LocalDateTime time(Timestamp value) {
        return value == null ? null : value.toLocalDateTime();
    }
}
