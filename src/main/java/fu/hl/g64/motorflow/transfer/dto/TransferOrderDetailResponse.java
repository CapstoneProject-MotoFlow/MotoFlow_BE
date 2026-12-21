package fu.hl.g64.motorflow.transfer.dto;

import fu.hl.g64.motorflow.discrepancy.entity.enums.DiscrepancyCaseStatus;
import fu.hl.g64.motorflow.discrepancy.entity.enums.ResolutionType;
import fu.hl.g64.motorflow.discrepancy.entity.enums.WrongItemReceiptStatus;
import fu.hl.g64.motorflow.operation.dto.AttachmentResponse;
import fu.hl.g64.motorflow.receiving.entity.enums.GoodsReceiptNoteStatus;
import fu.hl.g64.motorflow.receiving.entity.enums.ReceiptType;
import fu.hl.g64.motorflow.transfer.entity.enums.TransferOrderStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * UC-73. For Staff the reconciliation figures are null and {@code discrepancies} is empty: they see only what to
 * prepare or receive. {@code unitCost} of a lot is for the Owner only (BR-72). {@code attachments}: evidence of the
 * dispatch (UC-74) and extra dispatch (UC-75), empty for Staff. GVHD 24/11: {@code discrepancyAcknowledgedBy/At}
 * is who sent the reconciliation request and when, with {@code reconciliationNote}; its photos are the attachments of
 * purpose RECONCILIATION. {@code reconciliationConfirmedBy/At}: the source's BM who confirmed it.
 * {@code openDiscrepancy} is the closing rule while the order is RECONCILING: some part is still short, received
 * damaged or with wrong items, with a receiver miscount and a no-replacement decision already counted in. It is
 * false on the road (what is not received yet is no shortage) and once closed. Unlike {@code hasDiscrepancy}, which
 * stays true once the order has ever had a discrepancy.
 */
public record TransferOrderDetailResponse(
        long id, TransferOrderStatus status, Long replenishmentRequestId,
        long sourceStoreId, String sourceStoreName, long destStoreId, String destStoreName,
        Person createdBy, LocalDateTime createdAt,
        Person dispatchedBy, LocalDateTime dispatchedAt,
        String delivererName, String vehiclePlateNo,
        Person extraDispatchConfirmedBy, LocalDateTime extraDispatchConfirmedAt,
        Person closedBy, LocalDateTime closedAt,
        Person discrepancyAcknowledgedBy, LocalDateTime discrepancyAcknowledgedAt, String reconciliationNote,
        Person reconciliationConfirmedBy, LocalDateTime reconciliationConfirmedAt,
        List<Line> lines, List<Lot> lots, List<Receipt> receipts, List<Discrepancy> discrepancies,
        List<AttachmentResponse> attachments, boolean hasDiscrepancy, boolean openDiscrepancy,
        boolean awaitingReceiptConfirmation) {

    public record Person(long id, String fullName) {
    }

    /**
     * PM 23/11: {@code receivedQty} passed (đạt), {@code shortageQty} thiếu (dispatched less passed, damaged,
     * returned, lost and not to be replaced; a wrong item never counts), {@code unresolvedQty} chờ quyết (shortage
     * with no late delivery or no replacement chosen), {@code noReplacementQty} không giao bù, {@code lossQty} mất,
     * {@code wrongItemQty} giao sai, {@code wrongPendingQty} giao sai without a phiếu nhận hàng giao sai,
     * {@code wrongAwaitingSourceQty} on phiếu awaiting the source's BM, {@code wrongConfirmedQty} on phiếu it
     * confirmed, {@code wrongReturnedQty} handed back to the source and confirmed by it (GVHD 24/11; one awaiting it
     * counts in {@code wrongAwaitingSourceQty}, review 25/11), {@code latePendingQty} to come later and not arrived,
     * {@code receiverMiscounted} the Owner found the destination counted the line wrong (it then holds what was
     * dispatched and every other figure is 0). Staff see the current receipt limit ({@code receivableQty}).
     * {@code awaitingLateDecisionQty} counts ordinary shortages only. Substituted units require source confirmation
     * and are tracked separately in {@code awaitingRedispatchQty}.
     */
    public record Line(long productId, String sku, String partName, String baseUnit, int plannedQty,
                       Integer preparedQty, Integer dispatchedQty, Integer receivedQty, Integer returnedQty,
                       Integer lossQty, Integer extraReceivedQty, Integer extraDispatchedQty, Integer unresolvedQty,
                       Integer damagedQty, Integer shortageQty, Long makeupForCaseId, Integer wrongItemQty,
                       Integer wrongPendingQty, Integer wrongAwaitingSourceQty, Integer wrongConfirmedQty,
                       Integer wrongReturnedQty, Integer noReplacementQty, Integer latePendingQty,
                       Boolean receiverMiscounted, Integer legacyExcessQty, int receivableQty,
                       Integer awaitingRedispatchQty, Long redispatchedQty, boolean receiptCapped,
                       Integer awaitingLateDecisionQty) {
    }

    /** A lot taken out of the source on dispatch (BR-75). */
    public record Lot(long productId, long lotId, String manufacturerLotNo, LocalDate expiryDate, long quantity,
                      BigDecimal unitCost) {
    }

    /**
     * The delivery document fields are set for a TRANSFER_IN receipt recorded with its delivery document.
     * {@code inspectorId} is the user holding the receipt's INSPECTION task while it is still ASSIGNED (the one who may
     * record the count); null once the count is recorded or when no task is held.
     */
    public record Receipt(long id, ReceiptType receiptType, GoodsReceiptNoteStatus status, String deliveryDocumentNo,
                          LocalDate deliveryDocumentDate, String delivererName, String vehiclePlateNo,
                          LocalDateTime arrivedAt, LocalDateTime confirmedAt, Long inspectorId) {
    }

    /**
     * X-02: {@code makeupOpenQty} is how many more units a make-up order may still cover of this case (what nobody
     * decided on, less the make-up lines already on orders); 0 when the case is not open.
     */
    public record Discrepancy(long id, long productId, int shortQty, int wrongItemQty, int damagedQty, DiscrepancyCaseStatus status,
                              LocalDateTime openedAt, LocalDateTime closedAt, List<Event> events, int makeupOpenQty) {
    }

    /**
     * PM 23/11: a phiếu nhận hàng giao sai (RECEIVED_AS_OTHER_PRODUCT) carries the part really received, its
     * expiry and {@code status}; {@code recordedBy} made the event. GVHD 24/11: a hand-back (WRONG_ITEM_RETURNED)
     * carries the part and, review 25/11 (R-14), a status too; a rejected phiếu carries who rejected it, when and why; {@code attachments} are the photos.
     */
    public record Event(long id, ResolutionType resolutionType, int quantity, Long goodsReceiptNoteId,
                        Long adjustmentRequestId, String reason, LocalDateTime occurredAt,
                        LocalDateTime confirmedAt, Long receivedProductId, String receivedSku,
                        String receivedPartName, LocalDate receivedExpiryDate, WrongItemReceiptStatus status,
                        Person recordedBy, Person confirmedBy, Person rejectedBy, LocalDateTime rejectedAt,
                        String rejectionReason, List<AttachmentResponse> attachments) {
    }
}
