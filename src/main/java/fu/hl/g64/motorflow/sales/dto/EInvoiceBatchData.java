package fu.hl.g64.motorflow.sales.dto;

import fu.hl.g64.motorflow.sales.entity.enums.EInvoiceBuyerType;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * E-invoice export (PM 08/12): a walk-in file of a store, the completed orders the seller ticked among those of the
 * days from {@code dateFrom} to {@code dateTo}, whose buyers gave no details, for the accountant to issue their
 * e-invoices on MISA meInvoice with no buyer. The FE builds the Excel file from this.
 * <ul>
 * <li>{@code seller}: the household's tax code and the store, once for the file.</li>
 * <li>{@code orders}: oldest first, as they stand now (lines after the applied corrections). An order that later moved
 * to an invoice of its own stays with {@code buyerType} COMPANY (the buyer's tax code) or INDIVIDUAL (the buyer's
 * name, PM 11/12) and {@code switchedToCompanyAt}, when it moved whichever the type (name kept for the FE): the file
 * notes it and leaves its lines out. {@code correctedAfterExport}: a correction was applied after its last
 * export, so it should be exported again on its own.</li>
 * <li>{@code skipped}: on creation only (empty when read again), the ticked orders left out: ALREADY_EXPORTED when
 * another batch or an invoice with a tax code took it meanwhile, OPEN_CORRECTION while a correction waits (export
 * them in a later batch once it is settled), NOTHING_LEFT when the corrections took back everything delivered.</li>
 * </ul>
 */
public record EInvoiceBatchData(long id, long storeId, LocalDate dateFrom, LocalDate dateTo, long createdById,
                                String createdBy, LocalDateTime createdAt, EInvoiceData.Seller seller,
                                List<Order> orders, List<Skipped> skipped) {

    public record Order(long orderId, LocalDateTime completedAt, String paymentMethod,
                        List<EInvoiceData.Line> lines, long total, EInvoiceBuyerType buyerType,
                        LocalDateTime switchedToCompanyAt, int exportCount, LocalDateTime lastExportedAt,
                        Long lastExportedById, String lastExportedBy, boolean correctedAfterExport) {
    }

    public record Skipped(long orderId, LocalDateTime completedAt, Reason reason) {
    }

    public enum Reason {
        ALREADY_EXPORTED, OPEN_CORRECTION, NOTHING_LEFT
    }
}
