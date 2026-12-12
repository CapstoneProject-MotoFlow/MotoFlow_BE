package fu.hl.g64.motorflow.inventory.helper;

import fu.hl.g64.motorflow.inventory.entity.Lot;
import fu.hl.g64.motorflow.inventory.entity.LotBalance;
import fu.hl.g64.motorflow.inventory.entity.StockBalance;
import fu.hl.g64.motorflow.inventory.entity.enums.LotStatus;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.inventory.repository.LotBalanceRepository;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.SalesOrderLine;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.sales.repository.SalesOrderLineRepository;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Subquery;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * "Có thể bán" (D5): available stock, less the expired available stock, less what open sales orders hold (GVHD 20/11).
 * UC-47 (stock list, filter and summary), UC-48 and the replenishment suggestions use it. {@link #belowThreshold}
 * mirrors the query of JOB-02 ({@code StockBalanceRepository.findBelowThreshold}), so a change to one must be made to
 * the other.
 */
@Component
@RequiredArgsConstructor
public class SellableStock {

    private static final List<SalesOrderStatus> HOLDING_STATUSES = List.of(SalesOrderStatus.AWAITING_PICKING,
            SalesOrderStatus.PICKED, SalesOrderStatus.CONFIRMED);

    private final SalesOrderLineRepository salesLines;
    private final LotBalanceRepository lotBalances;

    /** "storeId:productId" → quantity held by the open sales orders of that store, for these parts. */
    public Map<String, Integer> heldByStore(Collection<Long> productIds) {
        Map<String, Integer> held = new HashMap<>();
        if (productIds.isEmpty()) {
            return held;
        }
        for (Object[] row : salesLines.reservedByStore(productIds)) {
            held.put(key((Long) row[0], (Long) row[1]), ((Number) row[2]).intValue());
        }
        return held;
    }

    /** productId → quantity held in one store by its open sales orders, leaving out {@code excludeOrderId} if given. */
    public Map<Long, Integer> heldInStore(long storeId, Collection<Long> productIds, Long excludeOrderId) {
        Map<Long, Integer> held = new HashMap<>();
        if (productIds.isEmpty()) {
            return held;
        }
        for (Object[] row : salesLines.reservedQuantities(storeId, productIds,
                excludeOrderId == null ? -1L : excludeOrderId)) {
            held.put((Long) row[0], ((Number) row[1]).intValue());
        }
        return held;
    }

    /** productId → available quantity in expired lots of one store (the same lots as the expiry columns of UC-47). */
    public Map<Long, Integer> expiredInStore(long storeId, Collection<Long> productIds, LocalDate today) {
        Map<Long, Integer> expired = new HashMap<>();
        if (productIds.isEmpty()) {
            return expired;
        }
        for (Object[] row : lotBalances.sumExpiryByStoreAndProduct(List.of(storeId), productIds, today, today)) {
            expired.put((Long) row[1], ((Number) row[2]).intValue());
        }
        return expired;
    }

    public static int sellable(int available, int expired, int held) {
        return Math.max(0, raw(available, expired, held));
    }

    /** JOB-02 and UC-47: the threshold is compared with the raw figure, which may be negative. */
    public static boolean below(Integer threshold, int available, int expired, int held) {
        return threshold != null && raw(available, expired, held) < threshold;
    }

    public static String key(Long storeId, Long productId) {
        return storeId + ":" + productId;
    }

    private static int raw(int available, int expired, int held) {
        return available - expired - held;
    }

    /**
     * The condition of {@link #below}, as a predicate on the stock balance. The expired and held quantities are
     * correlated subqueries with the same rules as {@link LotBalanceRepository#sumExpiryByStoreAndProduct} and
     * {@link SalesOrderLineRepository#reservedByStore}.
     */
    public static Specification<StockBalance> belowThreshold(LocalDate today) {
        return (root, query, cb) -> {
            Subquery<Integer> expiredSub = query.subquery(Integer.class);
            var lb = expiredSub.from(LotBalance.class);
            var lot = expiredSub.from(Lot.class);
            expiredSub.select(numeric(cb.coalesce(numeric(cb.sum(lb.<Integer>get("quantity"))), 0))).where(
                    cb.equal(lot.get("id"), lb.get("lotId")),
                    cb.equal(lb.get("stockStatus"), StockStatus.AVAILABLE),
                    cb.greaterThan(lb.<Integer>get("quantity"), 0),
                    cb.isNotNull(lot.get("expiryDate")),
                    cb.equal(lb.get("storeId"), root.get("storeId")),
                    cb.equal(lot.get("productId"), root.get("productId")),
                    cb.or(cb.lessThan(lot.<LocalDate>get("expiryDate"), today),
                            cb.equal(lot.get("status"), LotStatus.EXPIRED)));

            Subquery<Integer> heldSub = query.subquery(Integer.class);
            var line = heldSub.from(SalesOrderLine.class);
            var order = heldSub.from(SalesOrder.class);
            var requested = line.<Integer>get("requestedQty");
            var picked = line.<Integer>get("pickedQty");
            Expression<Integer> heldQty = cb.<Integer>selectCase()
                    .when(cb.equal(order.get("status"), SalesOrderStatus.AWAITING_PICKING), requested)
                    .when(cb.equal(order.get("status"), SalesOrderStatus.PICKED), cb.coalesce(picked, requested))
                    .otherwise(cb.coalesce(cb.coalesce(line.<Integer>get("deliveredQty"), picked), requested));
            heldSub.select(numeric(cb.coalesce(numeric(cb.sum(heldQty)), 0))).where(
                    cb.equal(order.get("id"), line.get("salesOrderId")),
                    cb.equal(order.get("storeId"), root.get("storeId")),
                    cb.equal(line.get("productId"), root.get("productId")),
                    order.get("status").in(HOLDING_STATUSES));

            Expression<Integer> available = root.get("availableQty");
            Expression<Integer> rawQty = numeric(cb.diff(cb.diff(available, numeric(expiredSub)), numeric(heldSub)));
            return cb.and(cb.isNotNull(root.get("lowStockThreshold")),
                    cb.lessThan(rawQty, root.<Integer>get("lowStockThreshold")));
        };
    }

    @SuppressWarnings("unchecked")
    private static Expression<Integer> numeric(Expression<?> expression) {
        return (Expression<Integer>) expression;
    }
}
