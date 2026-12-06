package fu.hl.g64.motorflow.receiving.entity;

import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.receiving.entity.enums.GoodsReceiptNoteStatus;
import fu.hl.g64.motorflow.receiving.entity.enums.ReceiptType;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** One actual delivery inspected at a warehouse: supplier delivery, transfer arrival, or goods returned to the source (BR-22, BR-61). */
@Entity
@Table(name = "goods_receipt_note")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class GoodsReceiptNote {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "receipt_type", nullable = false, length = 20)
    private ReceiptType receiptType;

    @Column(name = "purchase_order_id")
    private Long purchaseOrderId;

    @Column(name = "transfer_order_id")
    private Long transferOrderId;

    @Column(name = "delivery_document_no", length = 50)
    private String deliveryDocumentNo;

    @Column(name = "delivery_document_date")
    private LocalDate deliveryDocumentDate;

    @Column(name = "deliverer_name", length = 100)
    private String delivererName;

    @Column(name = "vehicle_plate_no", length = 20)
    private String vehiclePlateNo;

    @Column(name = "arrived_at", nullable = false)
    private LocalDateTime arrivedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 25)
    private GoodsReceiptNoteStatus status;

    @Column(name = "recorded_by")
    private Long recordedBy;

    @Column(name = "submitted_at")
    private LocalDateTime submittedAt;

    @Column(name = "recount_reason")
    private String recountReason;

    @Column(name = "confirmed_by")
    private Long confirmedBy;

    @Column(name = "confirmed_at")
    private LocalDateTime confirmedAt;

    @Column(name = "excess_decided_by")
    private Long excessDecidedBy;

    @Column(name = "excess_decided_at")
    private LocalDateTime excessDecidedAt;

    @Column(name = "inspection_note", length = 500)
    private String inspectionNote;

    /**
     * HKD item 5: the supplier's invoice, recorded when it arrives. Number, date, total and payment method come
     * together; the amount before tax, the rate (0, 5, 8 or 10%; empty for several rates or a seller household's sales
     * invoice) and the VAT are optional. They change no cost: the unit price on the PO already includes the VAT.
     */
    @Column(name = "supplier_invoice_number", length = 20)
    private String supplierInvoiceNumber;

    @Column(name = "supplier_invoice_date")
    private LocalDate supplierInvoiceDate;

    @Column(name = "supplier_invoice_amount_before_tax")
    private Long supplierInvoiceAmountBeforeTax;

    @Column(name = "supplier_invoice_vat_rate", precision = 4, scale = 2)
    private BigDecimal supplierInvoiceVatRate;

    @Column(name = "supplier_invoice_vat_amount")
    private Long supplierInvoiceVatAmount;

    @Column(name = "supplier_invoice_total")
    private Long supplierInvoiceTotal;

    @Enumerated(EnumType.STRING)
    @Column(name = "supplier_payment_method", length = 20)
    private PaymentMethod supplierPaymentMethod;

    /**
     * UC-106: a supplier delivery that arrived with its delivery document, waiting for a Staff member to inspect it.
     * Stock does not change until the Branch Manager confirms it (UC-44).
     */
    public static GoodsReceiptNote supplierDelivery(long purchaseOrderId, String deliveryDocumentNo,
                                                    LocalDate deliveryDocumentDate, String delivererName,
                                                    String vehiclePlateNo, LocalDateTime arrivedAt) {
        GoodsReceiptNote receipt = new GoodsReceiptNote();
        receipt.receiptType = ReceiptType.SUPPLIER_DELIVERY;
        receipt.purchaseOrderId = purchaseOrderId;
        receipt.deliveryDocumentNo = deliveryDocumentNo;
        receipt.deliveryDocumentDate = deliveryDocumentDate;
        receipt.delivererName = delivererName;
        receipt.vehiclePlateNo = vehiclePlateNo;
        receipt.arrivedAt = arrivedAt;
        receipt.status = GoodsReceiptNoteStatus.AWAITING_INSPECTION;
        return receipt;
    }

    /**
     * Transferred goods that arrived at the destination (TRANSFER_IN) or came back to the source (RETURN_TO_SOURCE),
     * waiting for a Staff member to inspect them. They carry no delivery document of their own.
     */
    public static GoodsReceiptNote transfer(ReceiptType receiptType, long transferOrderId, LocalDateTime arrivedAt) {
        if (receiptType == ReceiptType.SUPPLIER_DELIVERY) {
            throw new IllegalArgumentException("a supplier delivery has no transfer order");
        }
        GoodsReceiptNote receipt = new GoodsReceiptNote();
        receipt.receiptType = receiptType;
        receipt.transferOrderId = transferOrderId;
        receipt.arrivedAt = arrivedAt;
        receipt.status = GoodsReceiptNoteStatus.AWAITING_INSPECTION;
        return receipt;
    }

    /** Waiting for its inspection result, the first one or a recount (UC-43). */
    public boolean awaitsResult() {
        return status == GoodsReceiptNoteStatus.AWAITING_INSPECTION || status == GoodsReceiptNoteStatus.AWAITING_RECOUNT;
    }

    /**
     * UC-43 step 7: the inspection result waits for the Branch Manager. {@code arrivedAt} corrects the arrival time
     * the Staff member saw (screen 6.2.2), or keeps it when null.
     */
    public void submitResult(long recordedBy, LocalDateTime arrivedAt, String inspectionNote, LocalDateTime now) {
        require(awaitsResult(), "AWAITING_INSPECTION or AWAITING_RECOUNT");
        if (arrivedAt != null) {
            this.arrivedAt = arrivedAt;
        }
        this.recordedBy = recordedBy;
        this.inspectionNote = inspectionNote;
        submittedAt = now;
        status = GoodsReceiptNoteStatus.AWAITING_CONFIRMATION;
    }

    /** UC-44 Step 3_Return for recount: the same result goes back to be corrected; nothing is posted. */
    public void returnForRecount(String reason) {
        require(status == GoodsReceiptNoteStatus.AWAITING_CONFIRMATION, "AWAITING_CONFIRMATION");
        recountReason = reason;
        status = GoodsReceiptNoteStatus.AWAITING_RECOUNT;
    }

    /** UC-44 step 8. The database refuses a confirmer who recorded the result (BR-26). */
    public void confirm(long confirmedBy, LocalDateTime now) {
        require(status == GoodsReceiptNoteStatus.AWAITING_CONFIRMATION, "AWAITING_CONFIRMATION");
        this.confirmedBy = confirmedBy;
        confirmedAt = now;
        status = GoodsReceiptNoteStatus.CONFIRMED;
    }

    /** HKD item 5: records the supplier's invoice of this delivery, or replaces the one recorded. */
    public void recordSupplierInvoice(String number, LocalDate date, Long amountBeforeTax, BigDecimal vatRate,
                                      Long vatAmount, long total, PaymentMethod paymentMethod) {
        if (receiptType != ReceiptType.SUPPLIER_DELIVERY) {
            throw new IllegalStateException("goods receipt note " + id + " is not a supplier delivery");
        }
        supplierInvoiceNumber = number;
        supplierInvoiceDate = date;
        supplierInvoiceAmountBeforeTax = amountBeforeTax;
        supplierInvoiceVatRate = vatRate;
        supplierInvoiceVatAmount = vatAmount;
        supplierInvoiceTotal = total;
        supplierPaymentMethod = paymentMethod;
    }

    /** UC-45 step 7: Owner decided every excess line of the confirmed receipt. */
    public void recordExcessDecision(long decidedBy, LocalDateTime now) {
        require(status == GoodsReceiptNoteStatus.CONFIRMED, "CONFIRMED");
        excessDecidedBy = decidedBy;
        excessDecidedAt = now;
    }

    private void require(boolean ok, String expected) {
        if (!ok) {
            throw new IllegalStateException("goods receipt note " + id + " is " + status + ", expected " + expected);
        }
    }
}
