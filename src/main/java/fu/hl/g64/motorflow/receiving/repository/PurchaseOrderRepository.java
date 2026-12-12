package fu.hl.g64.motorflow.receiving.repository;

import fu.hl.g64.motorflow.receiving.entity.PurchaseOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PurchaseOrderRepository extends JpaRepository<PurchaseOrder, Long>,
        JpaSpecificationExecutor<PurchaseOrder> {

    /**
     * Home, one row for a Branch Manager's store: [purchase orders to assign, open stock counts and pending stock count
     * requests, replenishment requests sent and not closed]. The first column is the list's AWAITING_RECEIVING_ASSIGNMENT
     * tab: open POs with no SUPPLIER_RECEIVING task ASSIGNED on them.
     */
    @Query(value = """
            select
              (select count(*) from purchase_order p
               where p.store_id = :storeId and p.status in ('AWAITING_DELIVERY', 'RECEIVING')
                 and not exists (select 1 from warehouse_task t where t.purchase_order_id = p.id
                                 and t.task_type = 'SUPPLIER_RECEIVING' and t.status = 'ASSIGNED')),
              (select count(*) from stock_count c where c.store_id = :storeId and c.status in ('DRAFT', 'COUNTING'))
              + (select count(*) from stock_count_request r where r.store_id = :storeId and r.status = 'PENDING'),
              (select count(*) from replenishment_request q where q.requesting_store_id = :storeId
                 and q.status in ('AWAITING_COORDINATION', 'IN_PROGRESS'))
            """, nativeQuery = true)
    List<Object[]> branchWorkCounts(@Param("storeId") long storeId);

    /** The supplier page's POs; drafts are left out (PM 17/11, N4). */
    Page<PurchaseOrder> findBySupplierIdAndStatusNot(Long supplierId,
            fu.hl.g64.motorflow.receiving.entity.enums.PurchaseOrderStatus status, Pageable pageable);

    List<PurchaseOrder> findBySupplierIdAndStatusIn(Long supplierId,
            Collection<fu.hl.g64.motorflow.receiving.entity.enums.PurchaseOrderStatus> statuses);

    /**
     * The PO row, locked. Changing or cancelling a PO (UC-42) and recording its first GRN (UC-106) both lock it first,
     * so that a PO cannot change after a GRN was recorded for it (BR-21).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PurchaseOrder p where p.id = :id")
    Optional<PurchaseOrder> findByIdForUpdate(long id);
}
