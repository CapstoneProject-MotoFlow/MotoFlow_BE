package fu.hl.g64.motorflow.report.dto;

import fu.hl.g64.motorflow.sales.entity.enums.EInvoiceBuyerType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * E-invoice export (PM 08/12), sales report tab "HĐĐT theo ngày": the completed orders of the days chosen, completed
 * on or after {@code startDate} (motoflow.household.invoice-required-from), oldest first. {@code from} is moved up
 * to {@code startDate} when earlier.
 * <ul>
 * <li>{@code buyerType}: COMPANY (exported with the buyer's tax code), CONSUMER (in a walk-in batch) or null (not
 * exported yet).</li>
 * <li>{@code amount}: the order total after the applied corrections. {@code vatRate} for reference.</li>
 * <li>{@code openCorrection}: a correction waits, so the order cannot be exported now; {@code correctedAfterExport}: a
 * correction was applied after the last export, so it should be exported again.</li>
 * </ul>
 */
public record EInvoiceReport(LocalDate from, LocalDate to, LocalDate startDate, Long storeId, List<Row> rows,
                             Totals totals) {

    public record Row(long orderId, LocalDateTime completedAt, long storeId, String storeName,
                      EInvoiceBuyerType buyerType, String buyerName, String buyerTaxCode, LocalDateTime lastExportedAt,
                      int exportCount, Long batchId, long amount, BigDecimal vatRate, boolean openCorrection,
                      boolean correctedAfterExport) {
    }

    /** {@code exported} + {@code notExported} = {@code orders}; {@code amount} over every row. */
    public record Totals(int orders, int exported, int notExported, long amount) {
    }
}
