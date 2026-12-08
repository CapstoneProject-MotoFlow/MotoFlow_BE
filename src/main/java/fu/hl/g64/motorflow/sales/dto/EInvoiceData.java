package fu.hl.g64.motorflow.sales.dto;

import fu.hl.g64.motorflow.sales.entity.enums.EInvoiceBuyerType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * E-invoice export (PM 08/12): what the accountant needs to issue the e-invoice of a completed order on MISA
 * meInvoice. MotoFlow issues no invoice; the FE builds the Excel file from this.
 * <ul>
 * <li>{@code seller}: the household's tax code and the selling store. The seller's name on the invoice is the
 * household's, as registered on MISA, so the file names the store only for the accountant to check.</li>
 * <li>{@code buyerType}: COMPANY or CONSUMER once exported, null before. {@code buyer}: for COMPANY the details saved
 * on the order; otherwise ({@code prefilled}) the details to start from when the buyer asks for an invoice with their
 * tax code: the customer profile, or what the order recorded of the customer. A walk-in file never shows a buyer.</li>
 * <li>{@code paymentMethod}: TM (cash only), CK (bank transfer only) or TM/CK (both, or any part on credit), from the
 * verified payments and the deposit the order took.</li>
 * <li>{@code vatRate}: for the accountant's reference only; a household's sales invoice does not show it (NĐ 254/2026
 * Điều 10.4.c).</li>
 * <li>{@code lines}: quantities delivered after the applied corrections, lines left with none dropped. The unit price
 * is the price sold at, the order's discount already in it, so there is no discount to show. {@code total} is their
 * sum.</li>
 * <li>{@code batch}: the walk-in batch the order went into, kept if it later moved to COMPANY.</li>
 * <li>{@code openCorrection}: a correction waits for approval or application, so the order cannot be exported now
 * (MSG379). {@code correctedAfterExport}: a correction was applied after the last export.</li>
 * </ul>
 */
public record EInvoiceData(long orderId, long storeId, LocalDateTime completedAt, Seller seller,
                           EInvoiceBuyerType buyerType, Buyer buyer, boolean prefilled, String paymentMethod,
                           BigDecimal vatRate, List<Line> lines, long total, int exportCount,
                           LocalDateTime lastExportedAt, Long lastExportedById, String lastExportedBy, Batch batch,
                           boolean openCorrection, boolean correctedAfterExport) {

    public record Seller(String taxCode, String storeName, String businessLocationCode, String address,
                         String phone) {
    }

    public record Buyer(String name, String taxCode, String address, String contact, String phone, String email) {
    }

    public record Line(int no, long productId, String sku, String partName, String unit, int quantity, long unitPrice,
                       long amount) {
    }

    public record Batch(long id, LocalDate dateFrom, LocalDate dateTo) {
    }
}
