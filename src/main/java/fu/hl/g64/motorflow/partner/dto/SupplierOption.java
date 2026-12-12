package fu.hl.g64.motorflow.partner.dto;

import fu.hl.g64.motorflow.partner.entity.Supplier;
import fu.hl.g64.motorflow.partner.entity.enums.SupplierStatus;

/** A supplier in a filter list: its id and name, and its status so that an inactive one can be marked. */
public record SupplierOption(long id, String supplierName, SupplierStatus status) {

    public static SupplierOption from(Supplier supplier) {
        return new SupplierOption(supplier.getId(), supplier.getSupplierName(), supplier.getStatus());
    }
}
