package fu.hl.g64.motorflow.catalog.dto;

import fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus;

import java.util.List;

/**
 * A row of SCR-07 / SCR-08. Stock fields describe the store being viewed and are null when no store is
 * viewed (Owner without {@code storeId}); {@code retailPrice} is null while no price is in effect.
 * {@code sellableQty} is available, less expired stock and less what open sales orders hold (D5);
 * {@code heldByOthersQty} is what those open orders hold, leaving out the one passed as {@code excludeOrderId}.
 */
public record ProductSummaryResponse(long id, String sku, String partName, String brand, String baseUnit,
                                     long categoryId, String categoryName, List<String> oemCodes,
                                     ProductStatus status, Long retailPrice, Integer availableQty,
                                     Integer sellableQty, Integer heldByOthersQty,
                                     String storageArea, String binLocation, String imageUrl) {
}
