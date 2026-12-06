package fu.hl.g64.motorflow.report.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Read-only figures for the reports (UC-87, UC-102, UC-89). Every query takes the period [{@code from}, {@code to})
 * and an optional store; nothing is saved. {@code unit} is 'day' or 'month' for date_trunc.
 */
@Repository
@RequiredArgsConstructor
public class ReportQueries {

    private static final String STORE = "(CAST(:storeId AS BIGINT) IS NULL OR %s = :storeId)";

    private final NamedParameterJdbcTemplate jdbc;

    private static MapSqlParameterSource params(Long storeId, LocalDateTime from, LocalDateTime to) {
        return new MapSqlParameterSource().addValue("storeId", storeId)
                .addValue("from", Timestamp.valueOf(from)).addValue("to", Timestamp.valueOf(to));
    }

    /** [store_id, day, orders, revenue, credit_sales] of sales orders completed in the period. */
    public List<Map<String, Object>> sales(Long storeId, LocalDateTime from, LocalDateTime to, String unit) {
        return jdbc.queryForList("""
                SELECT o.store_id, CAST(date_trunc(:unit, o.completed_at) AS DATE) AS day, count(*) AS orders,
                       coalesce(sum(t.total), 0) AS revenue, coalesce(sum(r.original_amount), 0) AS credit_sales
                FROM sales_order o
                JOIN (SELECT l.sales_order_id,
                             sum(CAST(coalesce(l.delivered_qty, 0) AS BIGINT) * l.actual_unit_price) AS total
                      FROM sales_order_line l GROUP BY l.sales_order_id) t ON t.sales_order_id = o.id
                LEFT JOIN receivable r ON r.sales_order_id = o.id
                WHERE o.status = 'COMPLETED' AND o.completed_at >= :from AND o.completed_at < :to AND %s
                GROUP BY 1, 2""".formatted(STORE.formatted("o.store_id")),
                params(storeId, from, to).addValue("unit", unit));
    }

    /**
     * [store_id, day, order_payments, refunds, deposits_received, deposits_refunded, cash_collected,
     * transfer_collected] of order payments, refunds, deposits and deposits given back (PM 21/11) verified in the
     * period.
     */
    public List<Map<String, Object>> orderCollections(Long storeId, LocalDateTime from, LocalDateTime to,
                                                      String unit) {
        return jdbc.queryForList("""
                SELECT o.store_id, CAST(date_trunc(:unit, p.verified_at) AS DATE) AS day,
                       coalesce(sum(p.amount) FILTER (WHERE p.payment_type = 'ORDER_PAYMENT'), 0) AS order_payments,
                       coalesce(sum(p.amount) FILTER (WHERE p.payment_type = 'REFUND'), 0) AS refunds,
                       coalesce(sum(p.amount) FILTER (WHERE p.payment_type = 'DEPOSIT'), 0) AS deposits_received,
                       coalesce(sum(p.amount) FILTER (WHERE p.payment_type = 'DEPOSIT_REFUND'), 0) AS deposits_refunded,
                       coalesce(sum(CASE WHEN p.payment_type IN ('ORDER_PAYMENT', 'DEPOSIT') THEN p.amount
                                         ELSE -p.amount END) FILTER (WHERE p.payment_method = 'CASH'), 0)
                           AS cash_collected,
                       coalesce(sum(CASE WHEN p.payment_type IN ('ORDER_PAYMENT', 'DEPOSIT') THEN p.amount
                                         ELSE -p.amount END) FILTER (WHERE p.payment_method = 'BANK_TRANSFER'), 0)
                           AS transfer_collected
                FROM payment p
                JOIN sales_order o ON o.id = p.sales_order_id
                WHERE p.status = 'VERIFIED'
                  AND p.payment_type IN ('ORDER_PAYMENT', 'REFUND', 'DEPOSIT', 'DEPOSIT_REFUND')
                  AND p.verified_at >= :from AND p.verified_at < :to AND %s
                GROUP BY 1, 2""".formatted(STORE.formatted("o.store_id")),
                params(storeId, from, to).addValue("unit", unit));
    }

    /**
     * [store_id, day, deposits_applied, deposits_forfeited] (PM 21/11): deposit that releases put into the orders they
     * opened, and deposit the store kept when a waiting order was cancelled or its deposit expired, in the period.
     */
    public List<Map<String, Object>> depositMovements(Long storeId, LocalDateTime from, LocalDateTime to,
                                                      String unit) {
        return jdbc.queryForList("""
                SELECT m.store_id, CAST(date_trunc(:unit, m.at) AS DATE) AS day,
                       coalesce(sum(m.applied), 0) AS deposits_applied,
                       coalesce(sum(m.forfeited), 0) AS deposits_forfeited
                FROM (SELECT o.store_id, o.deposit_applied_at AS at, o.deposit_applied_amount AS applied, 0 AS forfeited
                      FROM sales_order o
                      WHERE o.deposit_applied_at IS NOT NULL
                      UNION ALL
                      SELECT o.store_id, o.deposit_forfeited_at, 0, o.deposit_forfeited_amount
                      FROM sales_order o
                      WHERE o.deposit_forfeited_at IS NOT NULL) m
                WHERE m.at >= :from AND m.at < :to AND %s
                GROUP BY 1, 2""".formatted(STORE.formatted("m.store_id")),
                params(storeId, from, to).addValue("unit", unit));
    }

    /**
     * When each allocation row started to count. BR-71: correcting a debt payment reverses its rows and writes new
     * ones; a row written by a correction counts from that correction's application, the others from the payment's
     * verification. The rows a row's own reverser also reversed were written with it, so they are left out.
     */
    private static final String ALLOCATIONS = """
            SELECT a.payment_id, a.receivable_id, a.allocated_amount, a.reversed_at, p.verified_at, p.payment_type,
                   p.payment_method,
                   (SELECT max(q.applied_at) FROM payment_allocation x
                    JOIN adjustment_request q ON q.id = x.reversed_by_adjustment_id
                    WHERE x.payment_id = a.payment_id AND x.id < a.id
                      AND x.reversed_by_adjustment_id IS DISTINCT FROM a.reversed_by_adjustment_id) AS rewritten_at
            FROM payment_allocation a
            JOIN payment p ON p.id = a.payment_id
            WHERE p.status = 'VERIFIED'""";

    /**
     * [store_id, day, debt_collected, debt_cash, debt_transfer]: debt payments verified in the period, by the store
     * of the debt paid, as they were recorded (BR-65). A later correction of the amount shows among the collection
     * corrections.
     */
    public List<Map<String, Object>> debtCollections(Long storeId, LocalDateTime from, LocalDateTime to,
                                                     String unit) {
        return jdbc.queryForList("""
                SELECT r.store_id, CAST(date_trunc(:unit, a.verified_at) AS DATE) AS day,
                       coalesce(sum(a.allocated_amount), 0) AS debt_collected,
                       coalesce(sum(a.allocated_amount) FILTER (WHERE a.payment_method = 'CASH'), 0) AS debt_cash,
                       coalesce(sum(a.allocated_amount) FILTER (WHERE a.payment_method = 'BANK_TRANSFER'), 0)
                           AS debt_transfer
                FROM (%s) a
                JOIN receivable r ON r.id = a.receivable_id
                WHERE a.payment_type = 'DEBT_PAYMENT' AND a.rewritten_at IS NULL
                  AND a.verified_at >= :from AND a.verified_at < :to AND %s
                GROUP BY 1, 2""".formatted(ALLOCATIONS, STORE.formatted("r.store_id")),
                params(storeId, from, to).addValue("unit", unit));
    }

    /**
     * [store_id, day, revenue_corrections, collection_corrections, receivable_corrections] of the amount lines of
     * requests applied in the period. A sales order correction changes the order's money by its whole amount; a
     * change of a refund counts against the money collected.
     */
    public List<Map<String, Object>> amountCorrections(Long storeId, LocalDateTime from, LocalDateTime to,
                                                       String unit) {
        return jdbc.queryForList("""
                SELECT q.store_id, CAST(date_trunc(:unit, q.applied_at) AS DATE) AS day,
                       coalesce(sum(a.amount_change) FILTER (WHERE q.sales_order_id IS NOT NULL), 0)
                           AS revenue_corrections,
                       coalesce(sum(CASE WHEN p.payment_type = 'REFUND' THEN -a.amount_change ELSE a.amount_change END)
                           FILTER (WHERE a.payment_id IS NOT NULL), 0) AS collection_corrections,
                       coalesce(sum(a.amount_change) FILTER (WHERE a.receivable_id IS NOT NULL), 0)
                           AS receivable_corrections
                FROM adjustment_request q
                JOIN adjustment_amount_line a ON a.adjustment_request_id = q.id
                LEFT JOIN payment p ON p.id = a.payment_id
                WHERE q.status = 'APPLIED' AND q.applied_at >= :from AND q.applied_at < :to AND %s
                GROUP BY 1, 2""".formatted(STORE.formatted("q.store_id")),
                params(storeId, from, to).addValue("unit", unit));
    }

    /**
     * [store_id, remaining]: debt left at {@code to}: original amounts of the debts recognised before it, with the
     * corrections applied before it, less what verified payments had allocated to them at that moment (BR-71).
     */
    public List<Map<String, Object>> receivableAt(Long storeId, LocalDateTime to) {
        return jdbc.queryForList("""
                SELECT r.store_id,
                       coalesce(sum(r.original_amount + coalesce(c.change, 0) - coalesce(p.paid, 0)), 0) AS remaining
                FROM receivable r
                LEFT JOIN (SELECT a.receivable_id, sum(a.amount_change) AS change
                           FROM adjustment_amount_line a
                           JOIN adjustment_request q ON q.id = a.adjustment_request_id
                           WHERE q.status = 'APPLIED' AND q.applied_at < :to AND a.receivable_id IS NOT NULL
                           GROUP BY a.receivable_id) c ON c.receivable_id = r.id
                LEFT JOIN (SELECT a.receivable_id, sum(a.allocated_amount) AS paid
                           FROM (%s) a
                           WHERE coalesce(a.rewritten_at, a.verified_at) < :to
                             AND (a.reversed_at IS NULL OR a.reversed_at >= :to)
                           GROUP BY a.receivable_id) p ON p.receivable_id = r.id
                WHERE r.recognized_at < :to AND %s
                GROUP BY r.store_id""".formatted(ALLOCATIONS, STORE.formatted("r.store_id")),
                new MapSqlParameterSource().addValue("storeId", storeId).addValue("to", Timestamp.valueOf(to)));
    }

    /**
     * Gross margin per store and part: [store_id, product_id, quantity, revenue, cost, correction_revenue,
     * correction_cost, write_off_value]. Sales: orders completed in the period; cost: their SALE_ISSUE movements.
     * Corrections and write-offs: requests applied in the period. {@code categoryId} also takes its sub-categories, at any depth.
     */
    public List<Map<String, Object>> margins(Long storeId, Long categoryId, Long productId, LocalDateTime from,
                                             LocalDateTime to) {
        String filter = STORE.formatted("x.store_id") + """
                 AND (CAST(:productId AS BIGINT) IS NULL OR x.product_id = :productId)
                 AND (CAST(:categoryId AS BIGINT) IS NULL OR x.product_id IN (
                      WITH RECURSIVE tree AS (
                          SELECT id FROM part_category WHERE id = :categoryId
                          UNION SELECT c.id FROM part_category c JOIN tree t ON c.parent_id = t.id)
                      SELECT pr.id FROM product pr JOIN tree t ON t.id = pr.category_id))""";
        return jdbc.queryForList("""
                WITH completed AS (
                    SELECT o.id, o.store_id FROM sales_order o
                    WHERE o.status = 'COMPLETED' AND o.completed_at >= :from AND o.completed_at < :to),
                sold AS (
                    SELECT o.store_id, l.product_id, sum(coalesce(l.delivered_qty, 0)) AS quantity,
                           sum(CAST(coalesce(l.delivered_qty, 0) AS BIGINT) * l.actual_unit_price) AS revenue
                    FROM completed o JOIN sales_order_line l ON l.sales_order_id = o.id
                    GROUP BY 1, 2),
                issued AS (
                    SELECT o.store_id, m.product_id, -sum(m.value) AS cost
                    FROM completed o JOIN stock_movement m ON m.sales_order_id = o.id
                    WHERE m.movement_type = 'SALE_ISSUE'
                    GROUP BY 1, 2),
                applied AS (
                    SELECT q.id, q.store_id, q.adjustment_type, q.sales_order_id FROM adjustment_request q
                    WHERE q.status = 'APPLIED' AND q.applied_at >= :from AND q.applied_at < :to),
                corrected AS (
                    SELECT q.store_id, m.product_id,
                           -sum(CAST(m.quantity_change AS BIGINT) * pr.price) AS correction_revenue,
                           -sum(m.value) AS correction_cost
                    FROM applied q
                    JOIN stock_movement m ON m.adjustment_request_id = q.id
                    JOIN (SELECT sales_order_id, product_id, max(actual_unit_price) AS price
                          FROM sales_order_line GROUP BY 1, 2) pr
                      ON pr.sales_order_id = q.sales_order_id AND pr.product_id = m.product_id
                    WHERE q.adjustment_type = 'DOCUMENT_CORRECTION'
                    GROUP BY 1, 2),
                written AS (
                    SELECT q.store_id, m.product_id, -sum(m.value) AS write_off_value
                    FROM applied q JOIN stock_movement m ON m.adjustment_request_id = q.id
                    WHERE q.adjustment_type = 'STOCK_LOSS'
                    GROUP BY 1, 2),
                keys AS (
                    SELECT store_id, product_id FROM sold UNION SELECT store_id, product_id FROM issued
                    UNION SELECT store_id, product_id FROM corrected UNION SELECT store_id, product_id FROM written)
                SELECT x.store_id, x.product_id,
                       coalesce(s.quantity, 0) AS quantity, coalesce(s.revenue, 0) AS revenue,
                       coalesce(i.cost, 0) AS cost, coalesce(c.correction_revenue, 0) AS correction_revenue,
                       coalesce(c.correction_cost, 0) AS correction_cost,
                       coalesce(w.write_off_value, 0) AS write_off_value
                FROM keys x
                LEFT JOIN sold s ON s.store_id = x.store_id AND s.product_id = x.product_id
                LEFT JOIN issued i ON i.store_id = x.store_id AND i.product_id = x.product_id
                LEFT JOIN corrected c ON c.store_id = x.store_id AND c.product_id = x.product_id
                LEFT JOIN written w ON w.store_id = x.store_id AND w.product_id = x.product_id
                WHERE %s""".formatted(filter),
                params(storeId, from, to).addValue("categoryId", categoryId).addValue("productId", productId));
    }

    // ----------------------------------------------------------------------------------------- HKD estimated tax

    /**
     * HKD items 2a and 7: the money corrections of sales orders, one row per applied request: [adjustment_request_id,
     * store_id, applied_at, sales_order_id, change, vat_change]. {@code change} is the whole amount change of the
     * request, as UC-87 counts it among the revenue corrections; {@code vat_change} the VAT in it at the order's rate,
     * rounded half away from zero to the đồng per request (as OrderPricing.vatAmount), null when the order has no rate.
     * The "Bán hàng" sheet uses it too, so both give the same VAT.
     */
    public static final String SALES_ORDER_CORRECTIONS = """
            SELECT q.id AS adjustment_request_id, q.store_id, q.applied_at, q.sales_order_id, c.change,
                   CAST(round(c.change * o.vat_rate / 100) AS BIGINT) AS vat_change
            FROM adjustment_request q
            JOIN (SELECT a.adjustment_request_id, CAST(sum(a.amount_change) AS BIGINT) AS change
                  FROM adjustment_amount_line a GROUP BY a.adjustment_request_id) c ON c.adjustment_request_id = q.id
            JOIN sales_order o ON o.id = q.sales_order_id
            WHERE q.status = 'APPLIED'""";

    /**
     * HKD item 7: [store_id, day, revenue, revenue_corrections, vat, vat_corrections, cost, correction_cost,
     * deposits_forfeited, without_vat] per store and day of the period, every store. Each source keeps the definition
     * of the queries above, so the figures match UC-87 and UC-102: orders completed (by completed_at) with the VAT
     * fixed on them and the cost of their SALE_ISSUE movements; sales order corrections applied (by applied_at) with
     * their VAT ({@link #SALES_ORDER_CORRECTIONS}) and the cost of their stock movements; deposits the store kept.
     * {@code without_vat} counts the completed orders and corrections that carry no VAT.
     */
    public List<Map<String, Object>> taxDays(LocalDateTime from, LocalDateTime to) {
        return jdbc.queryForList("""
                SELECT x.store_id, x.day, sum(x.revenue) AS revenue, sum(x.revenue_corrections) AS revenue_corrections,
                       sum(x.vat) AS vat, sum(x.vat_corrections) AS vat_corrections, sum(x.cost) AS cost,
                       sum(x.correction_cost) AS correction_cost, sum(x.deposits_forfeited) AS deposits_forfeited,
                       sum(x.without_vat) AS without_vat
                FROM (
                    SELECT o.store_id, CAST(o.completed_at AS DATE) AS day, t.total AS revenue,
                           CAST(0 AS BIGINT) AS revenue_corrections, coalesce(o.vat_amount, 0) AS vat,
                           CAST(0 AS BIGINT) AS vat_corrections, CAST(0 AS BIGINT) AS cost,
                           CAST(0 AS BIGINT) AS correction_cost, CAST(0 AS BIGINT) AS deposits_forfeited,
                           CASE WHEN o.vat_amount IS NULL THEN 1 ELSE 0 END AS without_vat
                    FROM sales_order o
                    JOIN (SELECT l.sales_order_id,
                                 CAST(sum(CAST(coalesce(l.delivered_qty, 0) AS BIGINT) * l.actual_unit_price) AS BIGINT)
                                     AS total
                          FROM sales_order_line l GROUP BY l.sales_order_id) t ON t.sales_order_id = o.id
                    WHERE o.status = 'COMPLETED' AND o.completed_at >= :from AND o.completed_at < :to
                    UNION ALL
                    SELECT o.store_id, CAST(o.completed_at AS DATE), 0, 0, 0, 0, -m.value, 0, 0, 0
                    FROM sales_order o
                    JOIN stock_movement m ON m.sales_order_id = o.id AND m.movement_type = 'SALE_ISSUE'
                    WHERE o.status = 'COMPLETED' AND o.completed_at >= :from AND o.completed_at < :to
                    UNION ALL
                    SELECT s.store_id, CAST(s.applied_at AS DATE), 0, s.change, 0, coalesce(s.vat_change, 0), 0, 0, 0,
                           CASE WHEN s.vat_change IS NULL THEN 1 ELSE 0 END
                    FROM (%s) s
                    WHERE s.applied_at >= :from AND s.applied_at < :to
                    UNION ALL
                    SELECT q.store_id, CAST(q.applied_at AS DATE), 0, 0, 0, 0, 0, -m.value, 0, 0
                    FROM adjustment_request q
                    JOIN stock_movement m ON m.adjustment_request_id = q.id
                    WHERE q.status = 'APPLIED' AND q.adjustment_type = 'DOCUMENT_CORRECTION'
                      AND q.sales_order_id IS NOT NULL AND q.applied_at >= :from AND q.applied_at < :to
                    UNION ALL
                    SELECT o.store_id, CAST(o.deposit_forfeited_at AS DATE), 0, 0, 0, 0, 0, 0,
                           o.deposit_forfeited_amount, 0
                    FROM sales_order o
                    WHERE o.deposit_forfeited_at >= :from AND o.deposit_forfeited_at < :to) x
                GROUP BY x.store_id, x.day
                ORDER BY x.day, x.store_id""".formatted(SALES_ORDER_CORRECTIONS), params(null, from, to));
    }

    // -------------------------------------------------------------------------------------------- UC-89 sheets

    /** Lines of the sales orders completed in the period, with their cost from the SALE_ISSUE movements. */
    public List<Map<String, Object>> salesLines(Long storeId, LocalDateTime from, LocalDateTime to) {
        return jdbc.queryForList("""
                SELECT o.id AS order_id, o.completed_at, s.store_name,
                       coalesce(cu.customer_name, o.customer_name_snapshot) AS customer, o.completion_type,
                       p.sku, p.part_name, p.base_unit, coalesce(l.delivered_qty, 0) AS quantity,
                       l.actual_unit_price, CAST(coalesce(l.delivered_qty, 0) AS BIGINT) * l.actual_unit_price AS amount,
                       coalesce((SELECT -sum(m.value) FROM stock_movement m WHERE m.sales_order_id = o.id
                                 AND m.product_id = l.product_id AND m.movement_type = 'SALE_ISSUE'), 0) AS cost
                FROM sales_order o
                JOIN sales_order_line l ON l.sales_order_id = o.id
                JOIN store s ON s.id = o.store_id
                JOIN product p ON p.id = l.product_id
                LEFT JOIN customer cu ON cu.id = o.customer_id
                WHERE o.status = 'COMPLETED' AND o.completed_at >= :from AND o.completed_at < :to AND %s
                ORDER BY o.completed_at, o.id, l.line_no""".formatted(STORE.formatted("o.store_id")),
                params(storeId, from, to));
    }

    /** Lines of the supplier deliveries confirmed in the period: the quantity taken into stock and its price. */
    public List<Map<String, Object>> purchaseLines(Long storeId, LocalDateTime from, LocalDateTime to) {
        return jdbc.queryForList("""
                SELECT g.id AS receipt_id, g.confirmed_at, s.store_name, su.supplier_name, g.purchase_order_id,
                       g.delivery_document_no, p.sku, p.part_name, p.base_unit,
                       l.passed_qty - CASE WHEN l.excess_decision = 'ACCEPTED' THEN 0 ELSE l.excess_qty END
                           AS quantity,
                       coalesce(l.unit_price, lo.purchase_unit_price) AS unit_price
                FROM goods_receipt_note g
                JOIN purchase_order po ON po.id = g.purchase_order_id
                JOIN store s ON s.id = po.store_id
                JOIN supplier su ON su.id = po.supplier_id
                JOIN goods_receipt_note_line l ON l.goods_receipt_note_id = g.id
                JOIN product p ON p.id = l.product_id
                LEFT JOIN lot lo ON lo.goods_receipt_note_line_id = l.id
                WHERE g.receipt_type = 'SUPPLIER_DELIVERY' AND g.status = 'CONFIRMED'
                  AND g.confirmed_at >= :from AND g.confirmed_at < :to AND %s
                ORDER BY g.confirmed_at, g.id, l.id""".formatted(STORE.formatted("po.store_id")),
                params(storeId, from, to));
    }

    /** Payments verified in the period: order payments, refunds, debt payments, deposits and deposits given back. */
    public List<Map<String, Object>> payments(Long storeId, LocalDateTime from, LocalDateTime to) {
        return jdbc.queryForList("""
                SELECT p.id, p.verified_at, p.payment_type, p.sales_order_id, p.payment_method,
                       p.transaction_reference, p.amount,
                       coalesce(o.store_id, (SELECT min(r.store_id) FROM payment_allocation a
                                             JOIN receivable r ON r.id = a.receivable_id
                                             WHERE a.payment_id = p.id)) AS store_id,
                       coalesce(cu.customer_name, o.customer_name_snapshot,
                                (SELECT min(c2.customer_name) FROM payment_allocation a
                                 JOIN receivable r ON r.id = a.receivable_id
                                 JOIN customer c2 ON c2.id = r.customer_id WHERE a.payment_id = p.id)) AS customer
                FROM payment p
                LEFT JOIN sales_order o ON o.id = p.sales_order_id
                LEFT JOIN customer cu ON cu.id = o.customer_id
                WHERE p.status = 'VERIFIED' AND p.verified_at >= :from AND p.verified_at < :to
                ORDER BY p.verified_at, p.id""", params(storeId, from, to)).stream()
                .filter(row -> storeId == null || storeId.equals(number(row.get("store_id"))))
                .toList();
    }

    /** Adjustment requests applied in the period, with their money and stock value changes. */
    public List<Map<String, Object>> adjustments(Long storeId, LocalDateTime from, LocalDateTime to) {
        return jdbc.queryForList("""
                SELECT q.id, q.applied_at, q.adjustment_type, s.store_name,
                       CASE WHEN q.sales_order_id IS NOT NULL THEN 'SALES_ORDER #' || q.sales_order_id
                            WHEN q.payment_id IS NOT NULL THEN 'PAYMENT #' || q.payment_id
                            WHEN q.goods_receipt_note_id IS NOT NULL THEN 'GOODS_RECEIPT_NOTE #' || q.goods_receipt_note_id
                            WHEN q.transfer_order_id IS NOT NULL THEN 'TRANSFER_ORDER #' || q.transfer_order_id
                            WHEN q.receivable_id IS NOT NULL THEN 'RECEIVABLE #' || q.receivable_id END AS source,
                       q.reason, u.full_name AS requested_by, d.full_name AS decided_by,
                       coalesce((SELECT sum(a.amount_change) FROM adjustment_amount_line a
                                 WHERE a.adjustment_request_id = q.id), 0) AS amount_change,
                       coalesce((SELECT sum(m.value) FROM stock_movement m
                                 WHERE m.adjustment_request_id = q.id), 0) AS stock_value_change
                FROM adjustment_request q
                JOIN store s ON s.id = q.store_id
                JOIN user_account u ON u.id = q.requested_by
                LEFT JOIN user_account d ON d.id = q.decided_by
                WHERE q.status = 'APPLIED' AND q.applied_at >= :from AND q.applied_at < :to AND %s
                ORDER BY q.applied_at, q.id""".formatted(STORE.formatted("q.store_id")),
                params(storeId, from, to));
    }

    public static long number(Object value) {
        return value == null ? 0 : ((Number) value).longValue();
    }
}
