package fu.hl.g64.motorflow.receivable.repository;

import fu.hl.g64.motorflow.receivable.entity.Payment;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    /**
     * Payments and refunds of the customer's orders, and payments of the customer's debts;
     * at one store, or at every store when {@code storeId} is null.
     */
    @Query("""
            select p from Payment p
            where p.salesOrderId in (select o.id from SalesOrder o
                      where o.customerId = :customerId and (:storeId is null or o.storeId = :storeId))
               or p.id in (select a.paymentId from PaymentAllocation a join Receivable r on r.id = a.receivableId
                      where r.customerId = :customerId and (:storeId is null or r.storeId = :storeId))""")
    Page<Payment> findByCustomer(Long customerId, Long storeId, Pageable pageable);

    /** Payments and refunds recorded at the store that nobody has verified or rejected yet. */
    @Query("""
            select count(p) from Payment p
            where p.status = fu.hl.g64.motorflow.receivable.entity.enums.PaymentStatus.UNVERIFIED
              and (p.salesOrderId in (select o.id from SalesOrder o where o.storeId = :storeId)
                   or p.id in (select a.paymentId from PaymentAllocation a join Receivable r on r.id = a.receivableId
                               where r.storeId = :storeId))""")
    long countUnverifiedAtStore(Long storeId);

    /** BR-45: a payment with the same transaction reference that was not rejected, so the money is not counted twice. */
    @Query("""
            select p from Payment p
            where lower(p.transactionReference) = lower(:reference)
              and p.status <> fu.hl.g64.motorflow.receivable.entity.enums.PaymentStatus.REJECTED
            order by p.id""")
    List<Payment> findByTransactionReference(String reference);

    /** Row lock: a correction of one payment waits for another correction of the same payment (UC-81 step 4). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.id = :id")
    Optional<Payment> findByIdForUpdate(long id);

    /** The payments and refunds of one order, oldest first (UC-60 step 2, UC-56 step 2). */
    List<Payment> findBySalesOrderIdOrderByRecordedAtAscIdAsc(Long salesOrderId);

    /** [payment id, sum of applied corrections of its amount] of the payments that have any (BR-49). */
    @Query("""
            select l.paymentId, sum(l.amountChange) from AdjustmentAmountLine l
            join AdjustmentRequest q on q.id = l.adjustmentRequestId
            where l.paymentId in :paymentIds
              and q.status = fu.hl.g64.motorflow.adjustment.entity.enums.AdjustmentRequestStatus.APPLIED
            group by l.paymentId""")
    List<Object[]> sumCorrections(Collection<Long> paymentIds);

    /**
     * Verified order payments minus verified refunds of one order, each with its applied corrections (BR-49).
     * A deposit is not money paid for the order.
     */
    @Query("""
            select coalesce(sum(
                (case when p.paymentType = fu.hl.g64.motorflow.receivable.entity.enums.PaymentType.REFUND
                      then -1 else 1 end)
                * (p.amount + coalesce((select sum(l.amountChange) from AdjustmentAmountLine l
                                        join AdjustmentRequest q on q.id = l.adjustmentRequestId
                                        where l.paymentId = p.id
                                          and q.status = fu.hl.g64.motorflow.adjustment.entity.enums.AdjustmentRequestStatus.APPLIED), 0))), 0)
            from Payment p
            where p.salesOrderId = :salesOrderId
              and p.status = fu.hl.g64.motorflow.receivable.entity.enums.PaymentStatus.VERIFIED
              and p.paymentType in (fu.hl.g64.motorflow.receivable.entity.enums.PaymentType.ORDER_PAYMENT,
                                    fu.hl.g64.motorflow.receivable.entity.enums.PaymentType.REFUND)""")
    long sumVerifiedNet(long salesOrderId);
}
