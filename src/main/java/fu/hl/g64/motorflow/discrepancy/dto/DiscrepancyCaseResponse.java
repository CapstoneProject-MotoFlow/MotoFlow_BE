package fu.hl.g64.motorflow.discrepancy.dto;

import fu.hl.g64.motorflow.discrepancy.entity.enums.ClosureType;
import fu.hl.g64.motorflow.discrepancy.entity.enums.GoodsKind;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DecisionStatus;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DecisionType;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DiscrepancyCaseStatus;
import fu.hl.g64.motorflow.discrepancy.entity.enums.ResolutionType;
import fu.hl.g64.motorflow.operation.dto.AttachmentResponse;

import java.time.LocalDateTime;
import java.util.List;

/**
 * A supplier discrepancy case (UC-46 step 2). No price is shown (BR-72).
 * <ul>
 *     <li>What the case holds: {@code shortQty}, {@code wrongItemQty}, {@code damagedQty} and
 *     {@code rejectedExcessQty}; the last three are goods kept at the store.</li>
 *     <li>What it requires: {@code returnRequiredQty} to hand back to the supplier, {@code replacementRequiredQty}
 *     to receive again, agreed apart from the return (BR-27). {@code replacementLimitQty} is the most that may be
 *     agreed to replace: short, wrong and damaged goods, never rejected excess, never more than the PO still lacked
 *     after the receipt (BR-67), and 0 for a case opened on a replacement delivery.</li>
 *     <li>What was done: returned, written off, replaced (accepted when a replacement GRN was confirmed), waived by
 *     agreement, and pending (on a replacement GRN not confirmed yet).</li>
 *     <li>What is left: {@code outstandingReturnQty}, {@code outstandingReplacementQty}; {@code openReplacementQty}
 *     is the part no replacement delivery is bringing yet, which a new replacement GRN or a waiver may take;
 *     {@code heldUndecidedQty} is held goods that are neither to be returned nor written off.</li>
 * </ul>
 * The {@code can...} flags tell what the signed-in user may do now: {@code canHandle} while more goods may go back
 * or the replacement may still change; {@code events} is filled on the detail only.
 * <p>GVHD 20/11 (PR 5): {@code damagedUndecidedQty} and {@code wrongUndecidedQty} are the held damaged and wrong goods
 * not decided yet, which Owner may take into stock; {@code canRequestAcceptance} (Branch Manager of the store or
 * Owner) asks for it, {@code canApproveAcceptance} (Owner) does it; {@code pendingRequests} are the requests waiting for
 * Owner, one per kind at most, DAMAGED then WRONG_ITEM (empty when none).</p>
 * <p>Góp ý UI 21/11: the return is agreed per kind: {@code wrongReturnRequiredQty} and {@code damagedReturnRequiredQty}
 * (the rejected excess always goes back), and what is still to hand back is {@code excessOutstandingReturnQty},
 * {@code wrongOutstandingReturnQty} and {@code damagedOutstandingReturnQty}; together they are
 * {@code returnRequiredQty} and {@code outstandingReturnQty}. A return event has its {@code goodsKind} (null on returns
 * recorded before).</p>
 * <p>Review 05/12 (W-01, W-03): {@code decidedByOwner} is the direction in force set or approved by the Owner (or one
 * with a proposal over it still waiting for the Owner), which a Branch Manager may only propose to change;
 * {@code proposalReason} is the reason given with a proposal awaiting the Owner (null otherwise).</p>
 */
public record DiscrepancyCaseResponse(
        long id, long goodsReceiptNoteId, boolean replacementDelivery, long purchaseOrderId,
        long supplierId, String supplierName, long storeId, String storeName,
        long productId, String sku, String partName, String baseUnit,
        int shortQty, int wrongItemQty, int damagedQty, int rejectedExcessQty,
        int returnRequiredQty, int replacementRequiredQty, int replacementLimitQty,
        int returnedQty, int writtenOffQty, int replacedQty, int waivedQty, int pendingReplacementQty,
        int outstandingReturnQty, int outstandingReplacementQty, int openReplacementQty, int heldUndecidedQty,
        boolean excessAwaitingDecision,
        DiscrepancyCaseStatus status, LocalDateTime openedAt, ClosureType closureType, String closureReason,
        Long closedById, String closedByName, LocalDateTime closedAt,
        boolean canHandle, boolean canRecordReturn, boolean canWaiveReplacement, boolean canCreateReplacement,
        List<Event> events, int damagedUndecidedQty, int wrongUndecidedQty, boolean canRequestAcceptance,
        boolean canApproveAcceptance, List<PendingRequest> pendingRequests,
        int wrongReturnRequiredQty, int damagedReturnRequiredQty, int excessOutstandingReturnQty,
        int wrongOutstandingReturnQty, int damagedOutstandingReturnQty,
        DecisionType decisionType, DecisionStatus decisionStatus, Integer proposedWrongReturnQty,
        Integer proposedDamagedReturnQty, Integer proposedReplacementQty, boolean needsOwner,
        Long decidedById, String decidedByName, LocalDateTime decidedAt,
        Long approvedById, String approvedByName, LocalDateTime approvedAt,
        boolean decisionLocked, boolean canApproveDecision, int documentShortQty,
        boolean decidedByOwner, String proposalReason) {

    /** GVHD 20/11 (PR 5): a request to take held goods into stock, waiting for Owner. */
    public record PendingRequest(String type, Long productId, String sku, String partName, int quantity, String note,
                                 long requestedById, String requestedByName, LocalDateTime requestedAt) {
    }

    /**
     * One action on the case, oldest first. A replacement is {@code confirmed} once its GRN is confirmed; its
     * {@code quantity} is then what that confirmation accepted.
     */
    public record Event(long id, ResolutionType type, int quantity, Long goodsReceiptNoteId, String reason,
                        Long recordedById, String recordedByName, LocalDateTime occurredAt, boolean confirmed,
                        LocalDateTime confirmedAt, List<AttachmentResponse> evidence, GoodsKind goodsKind) {
    }
}
