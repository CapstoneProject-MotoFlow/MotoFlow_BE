package fu.hl.g64.motorflow.catalog.dto;

import fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus;
import fu.hl.g64.motorflow.catalog.entity.enums.VehicleType;

/**
 * UC-13 filters, all optional. {@code q} matches SKU, name or OEM code; {@code categoryId} includes its
 * sub-categories; {@code storeId} picks the store whose stock is shown (default: the user's own).
 * {@code excludeOrderId} leaves out the hold of one sales order, the order being edited.
 */
public record ProductSearch(String q, Long categoryId, String brand, VehicleType vehicleType, Long vehicleModelId,
                            ProductStatus status, Boolean inStockOnly, Long storeId, Long excludeOrderId) {
}
