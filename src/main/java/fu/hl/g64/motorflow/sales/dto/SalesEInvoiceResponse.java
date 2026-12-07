package fu.hl.g64.motorflow.sales.dto;

import fu.hl.g64.motorflow.sales.einvoice.InvoiceIssueRequest.Buyer;
import fu.hl.g64.motorflow.sales.einvoice.InvoiceIssueRequest.Line;
import fu.hl.g64.motorflow.sales.einvoice.InvoiceIssueRequest.Seller;

import java.time.LocalDateTime;
import java.util.List;

/**
 * HKD item 2c: the invoice issued for a sales order, for the "Xem hóa đơn" page. {@code simulated} is true for the
 * simulator of this release: the page shows "HÓA ĐƠN GIẢ LẬP – KHÔNG CÓ GIÁ TRỊ PHÁP LÝ". {@code buyer} null means
 * "Bán cho người tiêu dùng". {@code invoiceNumber} is the 8-digit number also written on the order. No VAT rate or
 * amount: a household's sales invoice has none.
 */
public record SalesEInvoiceResponse(long orderId, String provider, boolean simulated, String invoiceSymbol,
                                    String invoiceNumber, String taxAuthorityCode, String lookupCode,
                                    LocalDateTime issuedAt, String issuedBy, Seller seller, Buyer buyer,
                                    List<Line> lines, long total) {
}
