package fu.hl.g64.motorflow.receiving.entity;

import fu.hl.g64.motorflow.receiving.entity.enums.ExcessDecision;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

/** Inspection result of one part in one delivery. */
@Entity
@Table(name = "goods_receipt_note_line")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GoodsReceiptNoteLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "goods_receipt_note_id", nullable = false)
    private Long goodsReceiptNoteId;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(name = "document_qty", nullable = false)
    private int documentQty;

    @Column(name = "delivered_qty", nullable = false)
    private int deliveredQty;

    @Column(name = "passed_qty", nullable = false)
    private int passedQty;

    @Column(name = "wrong_item_qty", nullable = false)
    private int wrongItemQty;

    @Column(name = "damaged_qty", nullable = false)
    private int damagedQty;

    @Column(name = "excess_qty", nullable = false)
    private int excessQty;

    /**
     * Transfer receipt only (PM 23/11): damaged units recorded above what was dispatched. Kept on the receipt and
     * never posted; {@link #damagedQty} holds the damaged units within the dispatch.
     */
    @Column(name = "damaged_beyond_qty", nullable = false)
    private int damagedBeyondQty;

    @Enumerated(EnumType.STRING)
    @Column(name = "excess_decision", nullable = false, length = 20)
    private ExcessDecision excessDecision;

    /** Review 05/12 (W-02): the reason the Owner gave for rejecting the excess (UC-45 step 3). */
    @Column(name = "excess_reject_reason", length = 255)
    private String excessRejectReason;

    @Column(name = "unit_price")
    private Long unitPrice;

    @Column(name = "manufacturer_lot_no", length = 50)
    private String manufacturerLotNo;

    @Column(name = "manufacture_date")
    private LocalDate manufactureDate;

    @Column(name = "expiry_date")
    private LocalDate expiryDate;

    /**
     * UC-106 step 6: one line per part the delivery is expected to bring, at the purchase price Owner agreed on the
     * PO (null for a part that has no PO price), with the quantity its delivery document lists. The other quantities
     * come with the inspection result (UC-43).
     */
    public static GoodsReceiptNoteLine expected(long goodsReceiptNoteId, long productId, Long unitPrice,
                                                int documentQty) {
        GoodsReceiptNoteLine line = new GoodsReceiptNoteLine();
        line.goodsReceiptNoteId = goodsReceiptNoteId;
        line.productId = productId;
        line.unitPrice = unitPrice;
        line.documentQty = documentQty;
        line.excessDecision = ExcessDecision.NOT_APPLICABLE;
        return line;
    }

    /** A part of a transfer receipt: {@code documentQty} is what is still expected of the transfer order. */
    public static GoodsReceiptNoteLine transfer(long goodsReceiptNoteId, long productId, int documentQty) {
        GoodsReceiptNoteLine line = new GoodsReceiptNoteLine();
        line.goodsReceiptNoteId = goodsReceiptNoteId;
        line.productId = productId;
        line.documentQty = documentQty;
        line.excessDecision = ExcessDecision.NOT_APPLICABLE;
        return line;
    }

    /**
     * BR-68: transfer excess is not Owner's decision; it waits for the source to confirm an extra dispatch and is
     * posted when the transfer order is closed.
     */
    /** PM 23/11: damaged units of a transfer receipt above the dispatched quantity, kept on the receipt only. */
    public void recordDamagedBeyond(int beyond) {
        if (beyond < 0) {
            throw new IllegalArgumentException("damaged beyond " + beyond + " is negative");
        }
        damagedBeyondQty = beyond;
    }

    public void settleTransferExcess(int excess) {
        if (excess < 0 || excess > passedQty) {
            throw new IllegalArgumentException("excess " + excess + " is outside 0.." + passedQty);
        }
        excessQty = excess;
    }

    /**
     * UC-43 step 3 and 6: the recorded quantities and printed lot data; passed = delivered - wrong item - damaged
     * (BR-24). The caller checked that wrong item + damaged does not exceed delivered (MSG27).
     */
    public void record(int documentQty, int deliveredQty, int wrongItemQty, int damagedQty, String manufacturerLotNo,
                       LocalDate manufactureDate, LocalDate expiryDate) {
        if (wrongItemQty + damagedQty > deliveredQty) {
            throw new IllegalArgumentException("wrong item and damaged exceed delivered on line " + id);
        }
        this.documentQty = documentQty;
        this.deliveredQty = deliveredQty;
        this.wrongItemQty = wrongItemQty;
        this.damagedQty = damagedQty;
        this.damagedBeyondQty = 0;
        this.passedQty = deliveredQty - wrongItemQty - damagedQty;
        this.manufacturerLotNo = manufacturerLotNo;
        this.manufactureDate = manufactureDate;
        this.expiryDate = expiryDate;
    }

    /** Short quantity = document quantity minus right-part delivered quantity (delivered - wrong item). */
    public int shortQty() {
        return Math.max(documentQty - (deliveredQty - wrongItemQty), 0);
    }

    /** BR-24 pure physical shortage (units that never arrived at all): document minus delivered. */
    public int physicalShortQty() {
        return Math.max(documentQty - deliveredQty, 0);
    }

    /**
     * UC-44 step 5 and 7: the passed quantity above what the PO or the replacement still expects is excess and waits
     * for Owner (BR-67); the rest goes into available stock.
     */
    public void settleExcess(int excess) {
        if (excess < 0 || excess > passedQty) {
            throw new IllegalArgumentException("excess " + excess + " is outside 0.." + passedQty);
        }
        excessQty = excess;
        excessDecision = excess > 0 ? ExcessDecision.AWAITING_OWNER : ExcessDecision.NOT_APPLICABLE;
    }

    /** What the confirmation put into available stock: passed minus excess. */
    public int acceptedQty() {
        return passedQty - excessQty;
    }

    /** UC-45 step 3: Owner accepts or rejects the whole excess of the line. */
    public void decideExcess(ExcessDecision decision) {
        decideExcess(decision, null);
    }

    /**
     * UC-45 step 3 with the Owner's reason. Review 05/12 (W-02): the reason is kept only for a rejection, stripped.
     */
    public void decideExcess(ExcessDecision decision, String rejectReason) {
        if (excessDecision != ExcessDecision.AWAITING_OWNER
                || (decision != ExcessDecision.ACCEPTED && decision != ExcessDecision.REJECTED)) {
            throw new IllegalStateException("line " + id + " excess is " + excessDecision + ", cannot become " + decision);
        }
        excessDecision = decision;
        excessRejectReason = decision == ExcessDecision.REJECTED && rejectReason != null ? rejectReason.strip() : null;
    }
}
