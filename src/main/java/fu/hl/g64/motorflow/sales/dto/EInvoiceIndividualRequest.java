package fu.hl.g64.motorflow.sales.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * E-invoice export (PM 11/12): an individual buyer who asked for an invoice with their name. Only the name is
 * required. {@code taxCode} is optional: the 12-digit personal identification number or a 10-digit personal tax code,
 * only trimmed. There is no contact: the buyer is the person named. {@code reason} is the seller's note when exporting
 * again; optional.
 */
public record EInvoiceIndividualRequest(
        @NotBlank(message = "Vui lòng nhập họ tên người mua.")
        @Size(max = 400, message = "Họ tên người mua tối đa 400 ký tự.")
        String name,
        @Pattern(regexp = "^\\s*$|^\\s*([0-9]{10}|[0-9]{12})\\s*$",
                message = "Số định danh cá nhân gồm 12 chữ số, hoặc mã số thuế cá nhân gồm 10 chữ số.")
        String taxCode,
        @Size(max = 500, message = "Địa chỉ tối đa 500 ký tự.")
        String address,
        @Pattern(regexp = "^\\s*$|^\\s*(?=(?:[^0-9]*[0-9]){8})[0-9+ ]{8,20}\\s*$", message = "Số điện thoại gồm 8–20 chữ số.")
        String phone,
        @Email(message = "Email không đúng định dạng.")
        @Size(max = 100, message = "Email tối đa 100 ký tự.")
        String email,
        @Size(max = 500, message = "Lý do tối đa 500 ký tự.")
        String reason) {
}
