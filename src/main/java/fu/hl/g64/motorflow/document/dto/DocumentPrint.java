package fu.hl.g64.motorflow.document.dto;

import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * UC-80: what a printed form shows; the front end lays it out, prints it or saves it as PDF. Unit prices and amounts
 * of a goods receipt note are null except for Owner (BR-72); a stock issue note carries no prices.
 * {@code store}: the issuing store; {@code counterpart}: the customer, supplier or other store.
 * <p>
 * PM 21/11 (BE-9): {@code title} is the heading to print ("Phiếu thu tiền cọc" for a deposit); {@code layout} is how a
 * sales invoice is laid out, null on the other forms.
 * <p>
 * HKD item 2a: {@code invoiceNumber} is the number of the invoice issued for the order, on a sales invoice once the
 * seller entered it; null otherwise.
 * <p>
 * HKD item 5: {@code supplierInvoice} is the supplier's invoice of a goods receipt note once recorded, for Owner and
 * Branch Managers; null otherwise.
 * <p>
 * HKD item 6a: a transfer order prints as "Phiếu chuyển kho nội bộ" ({@code title}) with who carried the goods
 * ({@code transport}) and, in {@code note}, that internal transfers carry no invoice (NĐ 254 Điều 7.8.a).
 */
public record DocumentPrint(PrintForm form, DocumentType documentType, long id, String number, String status,
                            LocalDateTime documentDate, LocalDateTime printedAt, String printedBy, Party store,
                            Party counterpart, List<Line> lines, Totals totals, Payment payment, String note,
                            String title, PrintLayout layout, String invoiceNumber, SupplierInvoice supplierInvoice,
                            Transport transport) {

    public DocumentPrint(PrintForm form, DocumentType documentType, long id, String number, String status,
                         LocalDateTime documentDate, LocalDateTime printedAt, String printedBy, Party store,
                         Party counterpart, List<Line> lines, Totals totals, Payment payment, String note,
                         String title, PrintLayout layout, String invoiceNumber, SupplierInvoice supplierInvoice) {
        this(form, documentType, id, number, status, documentDate, printedAt, printedBy, store, counterpart, lines,
                totals, payment, note, title, layout, invoiceNumber, supplierInvoice, null);
    }

    public DocumentPrint(PrintForm form, DocumentType documentType, long id, String number, String status,
                         LocalDateTime documentDate, LocalDateTime printedAt, String printedBy, Party store,
                         Party counterpart, List<Line> lines, Totals totals, Payment payment, String note,
                         String title, PrintLayout layout, String invoiceNumber) {
        this(form, documentType, id, number, status, documentDate, printedAt, printedBy, store, counterpart, lines,
                totals, payment, note, title, layout, invoiceNumber, null);
    }

    public DocumentPrint(PrintForm form, DocumentType documentType, long id, String number, String status,
                         LocalDateTime documentDate, LocalDateTime printedAt, String printedBy, Party store,
                         Party counterpart, List<Line> lines, Totals totals, Payment payment, String note) {
        this(form, documentType, id, number, status, documentDate, printedAt, printedBy, store, counterpart, lines,
                totals, payment, note, null, null, null, null);
    }

    /**
     * A store, customer or supplier as printed. For a store, {@code taxCode} is the household's (HKD item 1, the same
     * for every store) and {@code businessLocationCode} the store's own; a customer or supplier has no location code.
     */
    public record Party(Long id, String name, String address, String phone, String taxCode,
                        String businessLocationCode) {

        public Party(Long id, String name, String address, String phone, String taxCode) {
            this(id, name, address, phone, taxCode, null);
        }
    }

    /** HKD item 6a: who carried the transferred goods and in which vehicle (UC-74). */
    public record Transport(String delivererName, String vehiclePlateNo) {
    }

    /** HKD item 5: the supplier's invoice as recorded; the breakdown may be empty. */
    public record SupplierInvoice(String number, LocalDate date, Long amountBeforeTax, BigDecimal vatRate,
                                  Long vatAmount, long total, PaymentMethod paymentMethod) {
    }

    /** {@code quantity} is negative on an adjustment note line that takes stock out. */
    public record Line(int no, Long productId, String sku, String partName, String baseUnit, Long lotId,
                       String manufacturerLotNo, int quantity, Long unitPrice, Long amount) {
    }

    /**
     * Retail invoice: {@code referenceTotal} at reference prices, {@code discountAmount}, the order
     * {@code discountRate}, {@code total} to pay, {@code deposit} the deposit of the waiting order it was released from
     * (PM 21/11), {@code amountDue} = max(0, total − deposit − paid − credit) (what is still unpaid, "còn phải trả"),
     * {@code paid} (verified
     * payments minus refunds, without the deposit) and {@code credit} (put on the customer's debt). Other forms fill
     * {@code total} only, when it has a meaning for the reader. HKD item 2a: {@code vatRate} (percent) and
     * {@code vatAmount} are the VAT included in the total of a completed sale, fixed at completion; null otherwise.
     */
    public record Totals(Long referenceTotal, Long discountAmount, BigDecimal discountRate, Long total, Long paid,
                         Long credit, Long deposit, Long amountDue, BigDecimal vatRate, Long vatAmount) {

        public Totals(Long referenceTotal, Long discountAmount, BigDecimal discountRate, Long total, Long paid,
                      Long credit, Long deposit, Long amountDue) {
            this(referenceTotal, discountAmount, discountRate, total, paid, credit, deposit, amountDue, null, null);
        }

        public Totals(Long referenceTotal, Long discountAmount, BigDecimal discountRate, Long total, Long paid,
                      Long credit) {
            this(referenceTotal, discountAmount, discountRate, total, paid, credit, null, null);
        }
    }

    /**
     * The payment a receipt shows, and for a debt payment the receivables it paid. {@code depositExpiresOn}: the last
     * day of the deposit, on a deposit receipt (PM 21/11).
     */
    public record Payment(PaymentType paymentType, PaymentMethod paymentMethod, long amount, Long tenderedAmount,
                          Long changeGiven, String transactionReference, List<PaymentContent.Allocation> allocations,
                          LocalDate depositExpiresOn) {
    }
}
