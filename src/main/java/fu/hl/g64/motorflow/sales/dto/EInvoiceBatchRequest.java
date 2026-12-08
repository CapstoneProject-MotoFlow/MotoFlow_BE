package fu.hl.g64.motorflow.sales.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

/**
 * E-invoice export (PM 08/12): the walk-in file of a store for the orders the seller ticked among those completed on
 * the days from {@code from} to {@code to}, both included, at most 31 days (MSG264). The Owner picks the store too; a
 * Branch Manager may only give their own. An id that is not a completed order of that store and those days is ignored.
 */
public record EInvoiceBatchRequest(
        @NotNull(message = "Vui lòng chọn cửa hàng.")
        Long storeId,

        @NotNull(message = "Vui lòng chọn ngày bắt đầu.")
        LocalDate from,

        @NotNull(message = "Vui lòng chọn ngày kết thúc.")
        LocalDate to,

        @NotEmpty(message = "Vui lòng chọn ít nhất một đơn.")
        @Size(max = 1000, message = "Mỗi đợt tối đa 1000 đơn.")
        List<@NotNull(message = "Mã đơn không hợp lệ.") Long> orderIds) {
}
