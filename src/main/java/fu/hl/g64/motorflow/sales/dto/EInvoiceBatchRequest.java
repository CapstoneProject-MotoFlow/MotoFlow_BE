package fu.hl.g64.motorflow.sales.dto;

import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;

/**
 * E-invoice export (PM 08/12): the walk-in file of a store for the days from {@code from} to {@code to}, both
 * included, at most 31 days (MSG264). The Owner picks the store too; a Branch Manager may only give their own.
 */
public record EInvoiceBatchRequest(
        @NotNull(message = "Vui lòng chọn cửa hàng.")
        Long storeId,

        @NotNull(message = "Vui lòng chọn ngày bắt đầu.")
        LocalDate from,

        @NotNull(message = "Vui lòng chọn ngày kết thúc.")
        LocalDate to) {
}
