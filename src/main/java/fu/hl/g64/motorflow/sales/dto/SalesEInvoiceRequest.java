package fu.hl.g64.motorflow.sales.dto;

/**
 * HKD item 2c: "Ghi thông tin người mua lên hóa đơn". True puts the customer's name, address and tax code on the
 * invoice (a walk-in customer's name and address as recorded on the order); false or left out issues it "Bán cho người
 * tiêu dùng". Not kept on the order: only the invoice keeps what it printed.
 */
public record SalesEInvoiceRequest(Boolean buyerOnInvoice) {
}
