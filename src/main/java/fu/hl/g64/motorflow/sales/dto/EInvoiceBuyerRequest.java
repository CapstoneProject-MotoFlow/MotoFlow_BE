package fu.hl.g64.motorflow.sales.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * E-invoice export (PM 08/12): the buyer who asked for an invoice with their tax code. The tax code has 10 digits, 13
 * for a branch (saved as 0123456789-001, the dash added when missing), or 12: the personal identification number a
 * household business owner uses as tax code since 01/07/2025 (TT 86/2024). {@code reason} is the seller's note when
 * exporting again; optional.
 */
public record EInvoiceBuyerRequest(
        @NotBlank(message = "Vui lòng nhập tên đơn vị mua.")
        @Size(max = 400, message = "Tên đơn vị mua tối đa 400 ký tự.")
        String name,
        @NotBlank(message = "Vui lòng nhập mã số thuế người mua.")
        @Pattern(regexp = "^\\s*([0-9]{10}(-?[0-9]{3})?|[0-9]{12})\\s*$",
                message = "Mã số thuế người mua gồm 10 chữ số, 13 chữ số (có dấu - sau chữ số thứ 10) hoặc 12 chữ số.")
        String taxCode,
        @NotBlank(message = "Vui lòng nhập địa chỉ người mua.")
        @Size(max = 500, message = "Địa chỉ tối đa 500 ký tự.")
        String address,
        @Size(max = 100, message = "Họ tên người mua hàng tối đa 100 ký tự.")
        String contact,
        @Pattern(regexp = "^\\s*$|^\\s*(?=(?:[^0-9]*[0-9]){8})[0-9+ ]{8,20}\\s*$", message = "Số điện thoại gồm 8–20 chữ số.")
        String phone,
        @Email(message = "Email không đúng định dạng.")
        @Size(max = 100, message = "Email tối đa 100 ký tự.")
        String email,
        @Size(max = 500, message = "Lý do tối đa 500 ký tự.")
        String reason) {
}
