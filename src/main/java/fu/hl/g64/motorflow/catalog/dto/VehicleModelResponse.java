package fu.hl.g64.motorflow.catalog.dto;

import fu.hl.g64.motorflow.catalog.entity.VehicleModel;
import fu.hl.g64.motorflow.catalog.entity.enums.VehicleModelStatus;
import fu.hl.g64.motorflow.catalog.entity.enums.VehicleType;

/**
 * {@code productCount}: the distinct parts linked to the model in the compatibility list. Damaged-goods variants count
 * too, since they copy the links of their part; the category count leaves them out. Null where the count is not read,
 * such as the vehicle models shown inside a part's detail.
 */
public record VehicleModelResponse(long id, String manufacturer, String modelName, VehicleType vehicleType,
                                   Short yearFrom, Short yearTo, VehicleModelStatus status, Long productCount) {

    public static VehicleModelResponse from(VehicleModel model) {
        return from(model, null);
    }

    public static VehicleModelResponse from(VehicleModel model, Long productCount) {
        return new VehicleModelResponse(model.getId(), model.getManufacturer(), model.getModelName(),
                model.getVehicleType(), model.getYearFrom(), model.getYearTo(), model.getStatus(), productCount);
    }
}
