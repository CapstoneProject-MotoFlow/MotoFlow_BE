package fu.hl.g64.motorflow.sales.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** HKD item 2a: the number of the invoice issued for a completed order, as printed on it; saved trimmed. */
public record InvoiceNumberRequest(
        @NotBlank(message = "Vui lòng nhập số hóa đơn.")
        @Size(max = 20, message = "Số hóa đơn tối đa 20 ký tự.")
        String invoiceNumber) {
}
