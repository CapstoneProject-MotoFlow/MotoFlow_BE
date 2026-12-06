package fu.hl.g64.motorflow.receiving.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;

/**
 * HKD item 5: the supplier's invoice of a delivery, as printed on it. The number is saved trimmed and its format is not
 * checked. {@code vatRate} is 0, 5, 8 or 10, or left out for an invoice with several rates or a seller household's
 * sales invoice; {@code amountBeforeTax} and {@code vatAmount} are optional too.
 */
public record SupplierInvoiceRequest(
        @NotBlank(message = "Vui lòng nhập số hóa đơn.")
        @Size(max = 20, message = "Số hóa đơn tối đa 20 ký tự.")
        String invoiceNumber,

        @NotNull(message = "Vui lòng nhập ngày hóa đơn.")
        LocalDate invoiceDate,

        @PositiveOrZero(message = "Tiền hàng không được âm.")
        @Max(value = 100_000_000_000L, message = "Tiền hàng tối đa 100.000.000.000 đ.")
        Long amountBeforeTax,

        BigDecimal vatRate,

        @PositiveOrZero(message = "Tiền thuế không được âm.")
        @Max(value = 100_000_000_000L, message = "Tiền thuế tối đa 100.000.000.000 đ.")
        Long vatAmount,

        @NotNull(message = "Vui lòng nhập tổng tiền thanh toán.")
        @Positive(message = "Tổng tiền thanh toán phải lớn hơn 0.")
        @Max(value = 100_000_000_000L, message = "Tổng tiền thanh toán tối đa 100.000.000.000 đ.")
        Long total,

        @NotNull(message = "Vui lòng chọn hình thức thanh toán.")
        PaymentMethod paymentMethod) {

    /** The rates a VAT invoice may carry. */
    private static final Set<BigDecimal> VAT_RATES = Set.of(BigDecimal.ZERO, BigDecimal.valueOf(5),
            BigDecimal.valueOf(8), BigDecimal.TEN);

    @JsonIgnore
    @AssertTrue(message = "Thuế suất chỉ là 0, 5, 8 hoặc 10%.")
    public boolean isVatRateAllowed() {
        return vatRate == null || VAT_RATES.stream().anyMatch(rate -> rate.compareTo(vatRate) == 0);
    }
}
