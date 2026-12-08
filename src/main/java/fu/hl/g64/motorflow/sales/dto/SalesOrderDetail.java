package fu.hl.g64.motorflow.sales.dto;

import fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus;
import fu.hl.g64.motorflow.operation.dto.AttachmentResponse;
import fu.hl.g64.motorflow.operation.entity.enums.WarehouseTaskStatus;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentStatus;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentType;
import fu.hl.g64.motorflow.sales.entity.enums.CompletionType;
import fu.hl.g64.motorflow.sales.entity.enums.CreditDecision;
import fu.hl.g64.motorflow.sales.entity.enums.DepositStatus;
import fu.hl.g64.motorflow.sales.entity.enums.EInvoiceBuyerType;
import fu.hl.g64.motorflow.sales.entity.enums.PriceType;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.sales.helper.PickingGuide.LotToPick;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * UC-54 View Sales Order Detail. A Branch Manager of the store and Owner see everything; the Staff member picking it
 * sees the parts, quantities, places and lots to pick, without prices, totals, contact details or history.
 *
 * <p>{@code quantityBasis} says which quantities the totals use: REQUESTED until the order is confirmed, DELIVERED
 * after (BR-14, BR-37). {@code discountThreshold} is the limit in effect now, for the form (screen 8.1.2).
 * {@code money} holds the payments, refunds, credit and receivable of the order (UC-54, UC-60, UC-61) and
 * {@code closing} its completion or cancellation; both are null for Staff. {@code note} is the seller's note on the
 * order, shown to the picker too.
 *
 * <p>GVHD 20/11: {@code splitFromOrderId} is the order this one came from ("tách từ BH-xxx").
 * {@code split} is filled only in the answer of the call that split the request: the order sold now, the waiting
 * order and the units the customer declined.</p>
 *
 * <p>PM 21/11: {@code deposit} is the deposit of a waiting order (null for Staff and for a draft).</p>
 *
 * <p>GVHD 24/11: {@code waitedForStock} once the order waited for stock (it stays after a release or a cancel);
 * {@code expectedReadyDate} the day the store expects its goods, if given.</p>
 *
 * <p>HKD item 2a: {@code tax} holds the VAT fixed at completion (null for Staff).</p>
 *
 * <p>E-invoice export (PM 08/12): {@code einvoice} says whether and how the completed order's data went to the
 * accountant; null for Staff and for an order not completed.</p>
 */
public record SalesOrderDetail(
        long id, int version, SalesOrderStatus status, long storeId, String storeName,
        Long customerId, String customerName, String customerPhone, String customerAddress, String note,
        PriceType priceType, BigDecimal discountRate, Picker picker,
        Long createdById, String createdBy, LocalDateTime createdAt, LocalDateTime updatedAt,
        Long confirmedById, String confirmedBy, LocalDateTime confirmedAt,
        String quantityBasis, Long referenceTotal, Long discountAmount, Long total, BigDecimal invoiceDiscountRate,
        BigDecimal discountThreshold, Money money, Closing closing, List<Line> lines, Actions actions,
        List<HistoryEntry> history, Long splitFromOrderId, Split split, Deposit deposit, boolean waitedForStock,
        LocalDate expectedReadyDate, Tax tax, EInvoice einvoice) {

    /**
     * GVHD 20/11: how one request was split. An order id is null when nothing went to it; {@code declinedOrderId} is
     * the cancelled order that keeps what the customer declined.
     */
    public record Split(Long salesOrderId, Long waitingOrderId, Long declinedOrderId, List<Declined> declined) {
    }

    /** Units of a part the customer asked for and chose not to take. */
    public record Declined(long productId, int quantity) {
    }

    /** This answer with the split of the call that made it. */
    public SalesOrderDetail withSplit(Split made) {
        return new SalesOrderDetail(id, version, status, storeId, storeName, customerId, customerName, customerPhone,
                customerAddress, note, priceType, discountRate, picker, createdById, createdBy, createdAt, updatedAt,
                confirmedById, confirmedBy, confirmedAt, quantityBasis, referenceTotal, discountAmount, total,
                invoiceDiscountRate, discountThreshold, money, closing, lines, actions, history, splitFromOrderId,
                made, deposit, waitedForStock, expectedReadyDate, tax, einvoice);
    }

    /**
     * HKD item 2a: {@code vatRate} (percent) and {@code vatAmount} (VND, included in the total) are fixed when the
     * order completes and stay null until then.
     */
    public record Tax(BigDecimal vatRate, Long vatAmount) {
    }

    /**
     * E-invoice export of a completed order. {@code exported} once its data went to the accountant ("Đã xuất HĐĐT");
     * {@code buyerType} COMPANY (exported on its own with the buyer's tax code) or CONSUMER (in a walk-in batch),
     * null before. {@code openCorrection}: a correction of the order waits for approval or application, so it cannot
     * be exported now (MSG379). {@code correctedAfterExport}: a correction was applied after the last export, so the
     * order should be exported again.
     */
    public record EInvoice(boolean exported, EInvoiceBuyerType buyerType, int exportCount, LocalDateTime lastExportedAt,
                           Long lastExportedById, String lastExportedBy, Long batchId, boolean openCorrection,
                           boolean correctedAfterExport) {
    }

    /**
     * PM 21/11: the deposit of a waiting order. {@code total} is the verified DEPOSIT money ({@code unverified} waits
     * for verification and does not count yet, BR-46); {@code applied} what releases took into their orders,
     * {@code refunded} what went back to the customer and {@code remaining} what the order still holds.
     * {@code status} is worked out on reading: EXPIRED once today is after {@code expiresOn}.
     * {@code forfeitedAmount} is what the store kept when the order was cancelled or its deposit expired (BE-7).
     * {@code expiryChanges} lists every change of the expiry date by the Branch Manager, oldest first.
     */
    public record Deposit(long total, long unverified, long applied, long refunded, long remaining,
                          LocalDate expiresOn, DepositStatus status, Long forfeitedAmount, LocalDateTime forfeitedAt,
                          Long forfeitedById, String forfeitedBy, List<ExpiryChange> expiryChanges) {
    }

    /** One change of a deposit's expiry date. */
    public record ExpiryChange(LocalDate oldDate, LocalDate newDate, Long changedById, String changedBy,
                               LocalDateTime changedAt) {
    }

    /** Who holds the picking task and where it stands. */
    public record Picker(long id, String name, WarehouseTaskStatus taskStatus) {
    }

    /**
     * One part. {@code shortQty} is requested minus picked once picked; {@code shortReason} is the picker's note on the
     * line, the reason when short or any remark when picked in full. {@code sellableQty}
     * is what the store can hand over now (available, not expired); {@code stockShortQty} what it lacks for the
     * quantity still to deliver. {@code pickFirst} lists the lots to take, earliest expiry first (BR-75).
     * GVHD 20/11: {@code sellableQty} leaves out what other open orders hold ({@code heldByOthersQty}).
     */
    public record Line(long id, int lineNo, long productId, String sku, String partName, String baseUnit,
                       ProductStatus productStatus, String storageArea, String binLocation,
                       int requestedQty, Integer pickedQty, Integer shortQty, String shortReason, Integer deliveredQty,
                       Long referencePrice, Long actualUnitPrice, Long lineTotal, int sellableQty, int stockShortQty,
                       List<LotToPick> pickFirst, int heldByOthersQty) {
    }

    /**
     * What the signed-in user may do with the order now. PM 21/11: {@code canRecordDeposit} for a seller of a waiting
     * order with a customer profile whose deposit has not expired; {@code canChangeDepositExpiry} and
     * {@code canForfeitDeposit} for the Owner or the store's Branch Manager (forfeit only once the deposit has
     * expired). A date left behind by a rejected deposit is not enough. {@code canRelease} is false once the deposit
     * has expired. {@code cancelForfeitsDeposit} means cancelling without a refund keeps the deposit the order still
     * holds. E-invoice export (PM 08/12): {@code canExportEInvoice} for a seller of a completed order with no
     * correction waiting and something left to invoice, as the export itself checks.
     */
    public record Actions(boolean canUpdate, boolean canAssignPicker, boolean canRecordPicking, boolean canConfirm,
                          boolean canRecordPayment, boolean canRefund, boolean canRecordCredit, boolean canComplete,
                          boolean canCancel, boolean canRelease, boolean canRecordDeposit,
                          boolean canChangeDepositExpiry, boolean canForfeitDeposit, boolean cancelForfeitsDeposit,
                          boolean canExportEInvoice) {
    }

    /**
     * Screen 8.2.2 and UC-60 step 2. {@code netCollected} = verified payments + {@code depositApplied} − verified
     * refunds (BR-49); {@code depositApplied} is the deposit the release of a waiting order put into this one (PM 21/11);
     * {@code remainingPayable} is what is still to be paid or put on credit, {@code overpaidAmount} what must be
     * refunded before completion (BR-50), {@code refundable} what may still be refunded (BR-48) and
     * {@code payableNow} what may still be recorded as paid while unverified payments wait (BR-47). Unverified rows do
     * not count; while any waits, the order can be neither completed nor cancelled.
     */
    public record Money(long total, long verifiedPaid, long verifiedRefunded, long netCollected,
                        long remainingPayable, long overpaidAmount, long refundable, long payableNow,
                        int unverifiedCount, List<PaymentRow> payments, Credit credit, Debt receivable,
                        long depositApplied) {
    }

    /**
     * One payment or refund of the order, oldest first. {@code amount} includes applied corrections;
     * {@code changeGiven} is the cash returned when the customer handed over more (BR-47).
     */
    public record PaymentRow(long id, PaymentType type, PaymentMethod method, long amount, Long tenderedAmount,
                             Long changeGiven, String transactionReference, PaymentStatus status, Long recordedById,
                             String recordedBy, LocalDateTime recordedAt, Long verifiedById, String verifiedBy,
                             LocalDateTime verifiedAt, String rejectionReason, List<AttachmentResponse> evidence) {
    }

    /** UC-61: the credit allowed for the current version (BR-42). */
    public record Credit(CreditDecision decision, Long amount, Long decidedById, String decidedBy,
                         LocalDateTime decidedAt) {
    }

    /** The receivable an order completed on credit created, with what is still owed on it (BR-53). */
    public record Debt(long id, long originalAmount, long remainingAmount, LocalDate dueDate,
                       LocalDateTime settledAt) {
    }

    /** How the order ended: completed (PAID or CREDIT) or cancelled with its reason. */
    public record Closing(CompletionType completionType, Long completedById, String completedBy,
                          LocalDateTime completedAt, Long cancelledById, String cancelledBy, LocalDateTime cancelledAt,
                          String cancellationReason) {
    }

    /**
     * One step: CREATED, VERSIONED (with its {@code cause}, UPDATE or DELIVERY), PICKER_ASSIGNED, PICKED, CONFIRMED,
     * PAYMENT_REJECTED, COMPLETED, CANCELLED, EINVOICE_EXPORTED, EINVOICE_BATCHED, EINVOICE_REEXPORTED (e-invoice
     * export, PM 08/12).
     * {@code version} is the version the step belongs to.
     */
    public record HistoryEntry(String action, Integer version, String cause, Long actorId, String actorName,
                               LocalDateTime occurredAt) {
    }
}
