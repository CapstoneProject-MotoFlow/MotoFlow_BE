package fu.hl.g64.motorflow.inventory.repository;

import fu.hl.g64.motorflow.inventory.entity.StockCountLine;
import org.springframework.data.jpa.repository.JpaRepository;

import fu.hl.g64.motorflow.inventory.entity.enums.StockCountStatus;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

public interface StockCountLineRepository extends JpaRepository<StockCountLine, Long> {

    /** The count's lines by part, then expiry (lines without a lot last), then id. */
    List<StockCountLine> findByStockCountIdOrderByProductIdAscExpiryDateAscIdAsc(Long stockCountId);

    /**
     * SC-1 (PM 19/11): [part id, count id] of the given parts already on a count of the warehouse in one of these
     * statuses, by count then part.
     */
    @Query("""
            select distinct l.productId, c.id from StockCountLine l, StockCount c
            where c.id = l.stockCountId and c.storeId = :storeId and c.status in :statuses
              and l.productId in :productIds
            order by c.id, l.productId""")
    List<Object[]> findPartsOnCounts(Long storeId, Collection<StockCountStatus> statuses,
                                     Collection<Long> productIds);

    /**
     * [count id, number of lines, number of lines that need Owner approval (as {@code needsApproval})] of the counts.
     */
    @Query("""
            select l.stockCountId, count(l),
                   sum(case when l.countedQty is not null
                             and (l.countedQty <> l.bookQty or l.damagedQty <> l.bookDamagedQty) then 1 else 0 end)
            from StockCountLine l where l.stockCountId in :countIds
            group by l.stockCountId""")
    List<Object[]> countLinesByCount(Collection<Long> countIds);

    /** [count id, counted minus book, part's moving average cost] of the counted lines that differ from the book. */
    @Query("""
            select l.stockCountId, l.countedQty - l.bookQty, p.movingAvgCost
            from StockCountLine l, Product p
            where p.id = l.productId and l.stockCountId in :countIds
              and l.countedQty is not null and l.countedQty <> l.bookQty""")
    List<Object[]> differencesWithCostByCount(Collection<Long> countIds);
}
