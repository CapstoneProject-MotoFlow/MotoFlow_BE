package fu.hl.g64.motorflow.sales.einvoice;

import java.time.LocalDateTime;
import java.util.List;

/**
 * HKD item 2c: what the invoice of a completed sales order says, as sent to the gateway (the content of a cash-register
 * invoice, NĐ 254 Điều 10.4). It is a household's sales invoice, so it carries no VAT rate or VAT amount.
 * {@code buyer} is null when the customer did not ask to be named: the invoice then reads "Bán cho người tiêu dùng".
 */
public record InvoiceIssueRequest(long orderId, long storeId, LocalDateTime issuedAt, Seller seller, Buyer buyer,
                                  List<Line> lines, long total) {

    /** The household's tax code and the selling store, the place of business printed on the invoice. */
    public record Seller(String taxCode, String storeName, String storeAddress, String businessLocationCode) {
    }

    public record Buyer(String name, String address, String taxCode) {
    }

    public record Line(String name, String unit, int quantity, long unitPrice, long amount) {
    }
}
