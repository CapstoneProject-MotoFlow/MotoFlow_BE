package fu.hl.g64.motorflow.transfer.dto;

import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.inventory.entity.StockBalance;

/**
 * Screen 7.1.2 "add all parts below threshold": one part to ask for, with enough to reach the threshold again.
 * The part is below threshold on its sellable stock (D5), so {@code suggestedQty} counts from that figure.
 */
public record LowStockSuggestionResponse(long productId, String sku, String partName, String baseUnit, int availableQty,
                                         int sellableQty, int lowStockThreshold, int suggestedQty) {

    public static LowStockSuggestionResponse from(StockBalance balance, Product part, int sellableQty) {
        return new LowStockSuggestionResponse(part.getId(), part.getSku(), part.getPartName(), part.getBaseUnit(),
                balance.getAvailableQty(), sellableQty, balance.getLowStockThreshold(),
                Math.max(balance.getLowStockThreshold() - sellableQty, 1));
    }
}
