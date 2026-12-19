package fu.hl.g64.motorflow.adjustment.dto;

import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;

import java.time.LocalDate;

/**
 * Stock of the named lot or the part and status (the order's own stock for transit losses).
 * currentQty and afterQty are a live projection until applied, then the balances immediately before and after
 * posting. Both are null when the historical balance is unknown. Only Owner sees costs (BR-72). Posted values
 * sum the actual movements, which are rounded separately. Mixed lot costs have no single unit cost.
 */
public record AdjustmentLineView(
        Long productId,
        String sku,
        String partName,
        String baseUnit,
        Long lotId,
        String manufacturerLotNo,
        LocalDate expiryDate,
        StockStatus stockStatus,
        int quantityChange,
        Integer currentQty,
        Integer afterQty,
        Long unitCost,
        Long value) {
}
