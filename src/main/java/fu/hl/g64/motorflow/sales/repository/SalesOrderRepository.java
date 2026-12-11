package fu.hl.g64.motorflow.sales.repository;

import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface SalesOrderRepository extends JpaRepository<SalesOrder, Long>, JpaSpecificationExecutor<SalesOrder> {

    /**
     * PM 21/11: what the releases of waiting order {@code id} took of its deposit: its own share (taken at its whole
     * release) plus what the orders split from it took. An order split from a waiting order is either one a partial
     * release sold, which holds only deposit taken from it, or a waiting order made from a short picking (GVHD 24/11),
     * which may hold a deposit of its own; the latter always has a deposit expiry date and is left out.
     */
    @Query("""
            select coalesce(sum(o.depositAppliedAmount), 0)
                   + coalesce((select sum(c.depositAppliedAmount) from SalesOrder c
                               where c.splitFromOrderId = :id and c.depositExpiresOn is null), 0)
            from SalesOrder o where o.id = :id""")
    long sumDepositAppliedFrom(long id);

    /** Row lock: updating, picking and confirming one order happen one after another (UC-55, UC-57, UC-58). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from SalesOrder o where o.id = :id")
    Optional<SalesOrder> findByIdForUpdate(long id);

    /** Orders for the customer (never a draft, PM 13/11), at one store or at every store when {@code storeId} is null. */
    @Query("""
            select o from SalesOrder o
            where o.customerId = :customerId and (:storeId is null or o.storeId = :storeId)
              and o.status <> fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.DRAFT""")
    Page<SalesOrder> findByCustomer(Long customerId, Long storeId, Pageable pageable);

    /**
     * Orders of the store needing BM attention on the home page: unassigned picking, awaiting confirmation, awaiting
     * completion. Only open orders are read.
     */
    @Query("""
            select coalesce(sum(case when o.status = fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.AWAITING_PICKING
                                          and not exists (select t.id from WarehouseTask t where t.salesOrderId = o.id
                                                          and t.status <> fu.hl.g64.motorflow.operation.entity.enums.WarehouseTaskStatus.CANCELLED)
                                     then 1L else 0L end), 0L) as toAssign,
                   coalesce(sum(case when o.status = fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.PICKED
                                     then 1L else 0L end), 0L) as awaitingConfirmation,
                   coalesce(sum(case when o.status = fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.CONFIRMED
                                     then 1L else 0L end), 0L) as awaitingCompletion
            from SalesOrder o
            where o.storeId = :storeId
              and o.status in (fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.AWAITING_PICKING,
                               fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.PICKED,
                               fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.CONFIRMED)""")
    HomeCounts countHomeWork(Long storeId);

    interface HomeCounts {
        long getToAssign();

        long getAwaitingConfirmation();

        long getAwaitingCompletion();
    }

    /**
     * Sales summary: [store id, orders completed in [from, to), their revenue (delivered quantity × actual unit price),
     * how many were completed on credit, the original amount of their receivables, what their customers paid (verified
     * payments − verified refunds, with applied corrections, + the deposit releases put into them, PM 21/11)], one row per store with any; every store when
     * {@code storeId} is null.
     */
    @Query(value = """
            SELECT o.store_id,
                   count(*),
                   coalesce(sum(t.total), 0),
                   count(*) FILTER (WHERE o.completion_type = 'CREDIT'),
                   coalesce(sum(r.original_amount), 0),
                   coalesce(sum(m.net), 0) + sum(o.deposit_applied_amount)
            FROM sales_order o
            JOIN (SELECT l.sales_order_id, sum(CAST(coalesce(l.delivered_qty, 0) AS BIGINT) * l.actual_unit_price) AS total
                  FROM sales_order_line l GROUP BY l.sales_order_id) t ON t.sales_order_id = o.id
            LEFT JOIN receivable r ON r.sales_order_id = o.id
            LEFT JOIN (SELECT p.sales_order_id,
                              sum(CASE WHEN p.payment_type = 'REFUND' THEN -1 ELSE 1 END
                                  * (p.amount + coalesce(c.amount_change, 0))) AS net
                       FROM payment p
                       LEFT JOIN (SELECT a.payment_id, sum(a.amount_change) AS amount_change
                                  FROM adjustment_amount_line a
                                  JOIN adjustment_request q ON q.id = a.adjustment_request_id
                                  WHERE q.status = 'APPLIED' AND a.payment_id IS NOT NULL
                                  GROUP BY a.payment_id) c ON c.payment_id = p.id
                       WHERE p.status = 'VERIFIED' AND p.payment_type IN ('ORDER_PAYMENT', 'REFUND')
                       GROUP BY p.sales_order_id) m ON m.sales_order_id = o.id
            WHERE o.status = 'COMPLETED' AND o.completed_at >= :from AND o.completed_at < :to
              AND (CAST(:storeId AS BIGINT) IS NULL OR o.store_id = :storeId)
            GROUP BY o.store_id""", nativeQuery = true)
    List<Object[]> sumCompletedByStore(Long storeId, LocalDateTime from, LocalDateTime to);

    /**
     * Sales summary: [store id, debt payments verified in [from, to), the part allocated to the store's receivables
     * (UC-66)], one row per store with any; every store when {@code storeId} is null.
     */
    @Query(value = """
            SELECT r.store_id, coalesce(sum(a.allocated_amount), 0)
            FROM payment p
            JOIN payment_allocation a ON a.payment_id = p.id
            JOIN receivable r ON r.id = a.receivable_id
            WHERE p.payment_type = 'DEBT_PAYMENT' AND p.status = 'VERIFIED'
              AND p.verified_at >= :from AND p.verified_at < :to
              AND a.reversed_at IS NULL
              AND (CAST(:storeId AS BIGINT) IS NULL OR r.store_id = :storeId)
            GROUP BY r.store_id""", nativeQuery = true)
    List<Object[]> sumDebtCollectedByStore(Long storeId, LocalDateTime from, LocalDateTime to);

    /**
     * FR 11.1.3 "Today's Collections": [store id, net money confirmed in [from, to)] of the order payments and deposits
     * less the refunds and deposit refunds verified in the period, whatever day their orders were completed. Counted as
     * the sales report counts them (by {@code verified_at}, store of the order), so both show the same figures. One row
     * per store with any; every store when {@code storeId} is null.
     */
    @Query(value = """
            SELECT o.store_id,
                   coalesce(sum(CASE WHEN p.payment_type IN ('ORDER_PAYMENT', 'DEPOSIT') THEN p.amount
                                     ELSE -p.amount END), 0)
            FROM payment p
            JOIN sales_order o ON o.id = p.sales_order_id
            WHERE p.status = 'VERIFIED'
              AND p.payment_type IN ('ORDER_PAYMENT', 'REFUND', 'DEPOSIT', 'DEPOSIT_REFUND')
              AND p.verified_at >= :from AND p.verified_at < :to
              AND (CAST(:storeId AS BIGINT) IS NULL OR o.store_id = :storeId)
            GROUP BY o.store_id""", nativeQuery = true)
    List<Object[]> sumConfirmedCollectionsByStore(Long storeId, LocalDateTime from, LocalDateTime to);

    /** The columns of {@link #depositFigures} and {@link #depositFiguresOf}. */
    String DEPOSIT_FIGURES = """
            SELECT o.id, o.deposit_expires_on, o.deposit_forfeited_at IS NOT NULL,
                   (SELECT coalesce(sum(p.amount), 0) FROM payment p WHERE p.sales_order_id = o.id
                      AND p.payment_type = 'DEPOSIT' AND p.status = 'VERIFIED'),
                   (SELECT coalesce(sum(p.amount), 0) FROM payment p WHERE p.sales_order_id = o.id
                      AND p.payment_type = 'DEPOSIT_REFUND' AND p.status = 'VERIFIED'),
                   o.deposit_applied_amount + (SELECT coalesce(sum(c.deposit_applied_amount), 0) FROM sales_order c
                      WHERE c.split_from_order_id = o.id AND c.deposit_expires_on IS NULL)
            FROM sales_order o
            WHERE o.deposit_expires_on IS NOT NULL""";

    /**
     * PM 21/11 (BE-8): [id, deposit expiry date, forfeited, verified deposits, deposit given back, deposit applied] of
     * every order of the store (every store when {@code storeId} is null) that has had a deposit.
     */
    @Query(value = DEPOSIT_FIGURES + " AND (CAST(:storeId AS BIGINT) IS NULL OR o.store_id = :storeId)",
            nativeQuery = true)
    List<Object[]> depositFigures(Long storeId);

    /** As {@link #depositFigures} for these orders. */
    @Query(value = DEPOSIT_FIGURES + " AND o.id IN (:ids)", nativeQuery = true)
    List<Object[]> depositFiguresOf(List<Long> ids);

    /**
     * Review 25/11 (R-07): marks a waiting order as told it is ready, only if no one did yet. Two checks committing at
     * once both read it untold; the second update waits for the first and then matches no row, so only one tells.
     */
    @Modifying(flushAutomatically = true)
    @Query("update SalesOrder o set o.readyNotifiedAt = :now "
            + "where o.id = :id and o.status = fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.AWAITING_STOCK "
            + "and o.readyNotifiedAt is null")
    int markReadyNotified(@Param("id") long id, @Param("now") LocalDateTime now);

    /**
     * Clears {@code ready_notified_at} with a single-column update so background readiness checks never dirty the
     * managed {@link SalesOrder} entity and overwrite concurrent updates to other columns.
     */
    @Modifying(flushAutomatically = true)
    @Query("update SalesOrder o set o.readyNotifiedAt = null "
            + "where o.id = :id and o.status = fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.AWAITING_STOCK "
            + "and o.readyNotifiedAt is not null")
    int clearReadyNotified(@Param("id") long id);

    /** E-invoice export (PM 08/12): the orders of a walk-in batch, oldest first. */
    List<SalesOrder> findByEinvoiceBatchIdOrderByCompletedAtAscIdAsc(Long einvoiceBatchId);
}
