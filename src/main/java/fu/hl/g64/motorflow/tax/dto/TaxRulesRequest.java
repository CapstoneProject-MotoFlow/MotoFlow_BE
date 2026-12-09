package fu.hl.g64.motorflow.tax.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * A whole new set of household tax rules and the day it applies from (today or later). Rates in percent, amounts in
 * VND. The PIT bands go up, lowest first, and the first one starts at {@code exemptLimit} (MSG385).
 */
public record TaxRulesRequest(
        @NotNull(message = "Vui lòng chọn ngày áp dụng.")
        LocalDate effectiveDate,

        @NotNull(message = "Vui lòng nhập thuế suất GTGT.")
        @DecimalMin(value = "0", message = "Tỷ lệ phải từ 0 đến 100%.")
        @DecimalMax(value = "100", message = "Tỷ lệ phải từ 0 đến 100%.")
        @Digits(integer = 3, fraction = 2, message = "Tỷ lệ có tối đa 2 chữ số thập phân.")
        BigDecimal vatRate,

        @NotNull(message = "Vui lòng nhập tỷ lệ TNCN tạm nộp.")
        @DecimalMin(value = "0", message = "Tỷ lệ phải từ 0 đến 100%.")
        @DecimalMax(value = "100", message = "Tỷ lệ phải từ 0 đến 100%.")
        @Digits(integer = 3, fraction = 2, message = "Tỷ lệ có tối đa 2 chữ số thập phân.")
        BigDecimal pitPrepayRate,

        @NotNull(message = "Vui lòng nhập ngưỡng doanh thu miễn thuế.")
        @Positive(message = "Ngưỡng doanh thu phải lớn hơn 0.")
        Long exemptLimit,

        @NotNull(message = "Vui lòng nhập ngưỡng doanh thu khai thuế theo tháng.")
        @Positive(message = "Ngưỡng doanh thu phải lớn hơn 0.")
        Long monthlyFilingLimit,

        @NotNull(message = "Vui lòng nhập các bậc thuế TNCN.")
        @Size(min = 1, max = 10, message = "Cần từ 1 đến 10 bậc thuế TNCN.")
        List<@NotNull(message = "Vui lòng nhập bậc thuế TNCN.") @Valid PitBand> pitBands,

        @Size(max = 255, message = "Ghi chú tối đa 255 ký tự.")
        String note) {

    /** Yearly revenue above {@code revenueAbove} pays {@code rate}% of income, up to the next band. */
    public record PitBand(
            @NotNull(message = "Vui lòng nhập mức doanh thu của bậc.")
            @PositiveOrZero(message = "Mức doanh thu không được âm.")
            Long revenueAbove,

            @NotNull(message = "Vui lòng nhập thuế suất của bậc.")
            @DecimalMin(value = "0", inclusive = false, message = "Thuế suất của bậc phải lớn hơn 0 và tối đa 100%.")
            @DecimalMax(value = "100", message = "Thuế suất của bậc phải lớn hơn 0 và tối đa 100%.")
            @Digits(integer = 3, fraction = 2, message = "Tỷ lệ có tối đa 2 chữ số thập phân.")
            BigDecimal rate) {
    }
}
