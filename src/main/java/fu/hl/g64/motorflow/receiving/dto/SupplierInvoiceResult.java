package fu.hl.g64.motorflow.receiving.dto;

import java.util.List;

/**
 * HKD item 5: the delivery with the invoice now recorded, and what looks wrong in it. The invoice is saved all the
 * same: MSG375 (amount before tax + VAT differs from the total), MSG376 (the total differs from the delivery's amount),
 * MSG377 (5 million đồng or more paid in cash).
 */
public record SupplierInvoiceResult(GoodsReceiptDetail receipt, List<Warning> warnings) {

    public record Warning(String code, String message) {
    }
}
