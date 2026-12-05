package fu.hl.g64.motorflow.inventory.repository;

import fu.hl.g64.motorflow.inventory.dto.LowStockRow;
import fu.hl.g64.motorflow.inventory.entity.StockBalance;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface StockBalanceRepository extends JpaRepository<StockBalance, Long>, JpaSpecificationExecutor<StockBalance> {

    /** [storeId, number of products with on-hand stock]. Goods in transit belong to no warehouse yet. */
    @Query("""
            select b.storeId, count(b) from StockBalance b
            where b.availableQty + b.awaitingInspectionQty + b.wrongItemQty + b.damagedQty
                  + b.awaitingSupplierReturnQty > 0
            group by b.storeId""")
    List<Object[]> countProductsInStockByStore();

    /** Products a warehouse still holds or is about to receive; a store cannot close while this is above zero. */
    @Query("""
            select count(b) from StockBalance b
            where b.storeId = :storeId
              and b.availableQty + b.awaitingInspectionQty + b.wrongItemQty + b.damagedQty
                  + b.awaitingSupplierReturnQty + b.inTransitQty > 0""")
    long countProductsHeldBy(Long storeId);

    /** Parts still on sale that the store is set up to sell (a row in its warehouse, e.g. copied in UC-05). */
    @Query("""
            select b.productId from StockBalance b join Product p on p.id = b.productId
            where b.storeId = :storeId
              and p.status = fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus.ACTIVE""")
    List<Long> findActiveProductIdsOf(Long storeId);

    List<StockBalance> findByStoreIdAndProductIdIn(Long storeId, Collection<Long> productIds);

    /**
     * UC-05: copies the storage area, bin location and low-stock threshold of the parts still on sale in one warehouse
     * into another, with no stock, in one statement. Only rows that set at least one of them are copied; quantities
     * take their DEFAULT 0. Returns the number of rows inserted.
     */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            insert into stock_balance (store_id, product_id, storage_area, bin_location, low_stock_threshold, updated_at)
            select :toStoreId, b.product_id, b.storage_area, b.bin_location, b.low_stock_threshold, :now
            from stock_balance b join product p on p.id = b.product_id
            where b.store_id = :fromStoreId and p.status = 'ACTIVE'
              and (b.storage_area is not null or b.bin_location is not null or b.low_stock_threshold is not null)
            order by b.product_id""", nativeQuery = true)
    int copySettings(long fromStoreId, long toStoreId, LocalDateTime now);

    /** Creates the empty row if it is missing; safe when two transactions do it at once. */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            insert into stock_balance (store_id, product_id, updated_at)
            values (:storeId, :productId, :now)
            on conflict (store_id, product_id) do nothing""", nativeQuery = true)
    void insertIfMissing(Long storeId, Long productId, LocalDateTime now);

    /** Bulk-creates empty rows if missing, in paired array order; safe when two transactions do it at once. */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            insert into stock_balance (store_id, product_id, updated_at)
            select u.s, u.p, :now from unnest(cast(:storeIds as bigint[]), cast(:productIds as bigint[])) as u(s, p)
            on conflict (store_id, product_id) do nothing""", nativeQuery = true)
    void insertIfMissingBatch(Long[] storeIds, Long[] productIds, LocalDateTime now);

    /** Row lock that serialises every posting for one part in one warehouse (BR-29). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from StockBalance b where b.storeId = :storeId and b.productId = :productId")
    Optional<StockBalance> findForUpdate(Long storeId, Long productId);

    /** The same lock for every part of one warehouse, in product id order. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select b from StockBalance b
            where b.storeId = :storeId and b.productId in :productIds
            order by b.productId""")
    List<StockBalance> findByStoreForUpdate(Long storeId, Collection<Long> productIds);

    /**
     * The lock of {@link #findByStoreForUpdate} without loading the rows, for a caller that reads stock under it and
     * then posts: a posting refreshes every balance the transaction already loaded, one statement each.
     */
    @Query(value = """
            select b.id from stock_balance b
            where b.store_id = :storeId and b.product_id in (:productIds)
            order by b.product_id
            for no key update""", nativeQuery = true)
    List<Long> lockByStore(Long storeId, Collection<Long> productIds);

    /**
     * Chain-wide quantity of a part that carries its moving average: everything held except goods that are not
     * accepted from the supplier (wrong item, damaged, awaiting return to supplier).
     */
    @Query("""
            select coalesce(sum(b.availableQty + b.awaitingInspectionQty + b.inTransitQty), 0)
            from StockBalance b where b.productId = :productId""")
    long sumValuedQuantity(Long productId);

    /** Chain-wide valued quantity per part id, for batch average recalculation. */
    @Query("""
            select b.productId, coalesce(sum(b.availableQty + b.awaitingInspectionQty + b.inTransitQty), 0)
            from StockBalance b where b.productId in :productIds
            group by b.productId""")
    List<Object[]> sumValuedQuantityByProductIdIn(Collection<Long> productIds);

    Optional<StockBalance> findByStoreIdAndProductId(Long storeId, Long productId);

    /** UC-47: the storage areas in use in one warehouse, or in every warehouse when {@code storeId} is null. */
    @Query("""
            select distinct b.storageArea from StockBalance b
            where b.storageArea is not null and (:storeId is null or b.storeId = :storeId)
            order by b.storageArea""")
    List<String> findStorageAreas(Long storeId);

    List<StockBalance> findByProductIdIn(Collection<Long> productIds);

    /**
     * JOB-02: parts still on sale, in active stores, whose sellable stock (available, not expired, less what open
     * sales orders hold since GVHD 20/11) is below the threshold set in UC-51. Expired lots are the same ones
     * {@link LotBalanceRepository#sumExpiryByStoreAndProduct} counts: past their expiry date or marked EXPIRED.
     */
    @Query("""
            select new fu.hl.g64.motorflow.inventory.dto.LowStockRow(b.storeId, b.productId, p.sku, p.partName,
                   b.availableQty,
                   b.availableQty - cast(coalesce((select sum(lb.quantity) from LotBalance lb, Lot l
                        where l.id = lb.lotId
                          and lb.stockStatus = fu.hl.g64.motorflow.inventory.entity.enums.StockStatus.AVAILABLE
                          and lb.quantity > 0 and l.expiryDate is not null
                          and lb.storeId = b.storeId and l.productId = b.productId
                          and (l.expiryDate < :today
                               or l.status = fu.hl.g64.motorflow.inventory.entity.enums.LotStatus.EXPIRED)), 0) as int)
                   - cast(coalesce((select sum(case
                            when so.status = fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.AWAITING_PICKING
                                then sl.requestedQty
                            when so.status = fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.PICKED
                                then coalesce(sl.pickedQty, sl.requestedQty)
                            else coalesce(sl.deliveredQty, sl.pickedQty, sl.requestedQty) end)
                        from fu.hl.g64.motorflow.sales.entity.SalesOrderLine sl,
                             fu.hl.g64.motorflow.sales.entity.SalesOrder so
                        where so.id = sl.salesOrderId and so.storeId = b.storeId and sl.productId = b.productId
                          and so.status in (fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.AWAITING_PICKING,
                                            fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.PICKED,
                                            fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.CONFIRMED)), 0) as int),
                   b.lowStockThreshold)
            from StockBalance b join Product p on p.id = b.productId join Store s on s.id = b.storeId
            where b.lowStockThreshold is not null
              and b.availableQty - cast(coalesce((select sum(lb2.quantity) from LotBalance lb2, Lot l2
                        where l2.id = lb2.lotId
                          and lb2.stockStatus = fu.hl.g64.motorflow.inventory.entity.enums.StockStatus.AVAILABLE
                          and lb2.quantity > 0 and l2.expiryDate is not null
                          and lb2.storeId = b.storeId and l2.productId = b.productId
                          and (l2.expiryDate < :today
                               or l2.status = fu.hl.g64.motorflow.inventory.entity.enums.LotStatus.EXPIRED)), 0) as int)
                   - cast(coalesce((select sum(case
                            when so2.status = fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.AWAITING_PICKING
                                then sl2.requestedQty
                            when so2.status = fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.PICKED
                                then coalesce(sl2.pickedQty, sl2.requestedQty)
                            else coalesce(sl2.deliveredQty, sl2.pickedQty, sl2.requestedQty) end)
                        from fu.hl.g64.motorflow.sales.entity.SalesOrderLine sl2,
                             fu.hl.g64.motorflow.sales.entity.SalesOrder so2
                        where so2.id = sl2.salesOrderId and so2.storeId = b.storeId and sl2.productId = b.productId
                          and so2.status in (fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.AWAITING_PICKING,
                                            fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.PICKED,
                                            fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus.CONFIRMED)), 0) as int)
                  < b.lowStockThreshold
              and p.status = fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus.ACTIVE
              and p.variantOfProductId is null
              and s.status = fu.hl.g64.motorflow.store.entity.enums.StoreStatus.ACTIVE
            order by b.storeId, p.sku""")
    List<LowStockRow> findBelowThreshold(LocalDate today);

    /** UC-91: the parts shelved in one storage area of a warehouse, by id. */
    @Query("select b.productId from StockBalance b where b.storeId = :storeId and b.storageArea = :area order by b.productId")
    List<Long> findProductIdsByStorageArea(Long storeId, String area);

    /** GVHD 20/11: the parts shelved in an area whatever the letter case of its name, as the defective area is matched. */
    @Query("select b.productId from StockBalance b where b.storeId = :storeId and lower(b.storageArea) = lower(:area) "
            + "order by b.productId")
    List<Long> findProductIdsByStorageAreaIgnoringCase(Long storeId, String area);

    /** GVHD 20/11: the parts with damaged goods in a warehouse, which a count of the defective area also counts. */
    @Query("select b.productId from StockBalance b where b.storeId = :storeId and b.damagedQty > 0 order by b.productId")
    List<Long> findProductIdsWithDamaged(Long storeId);
}
