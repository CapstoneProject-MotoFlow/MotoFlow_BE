package fu.hl.g64.motorflow.receiving.service;

import fu.hl.g64.motorflow.receiving.dto.SupplierInvoiceRequest;
import fu.hl.g64.motorflow.receiving.dto.SupplierInvoiceResult;
import fu.hl.g64.motorflow.security.AuthenticatedUser;

/** HKD item 5: the supplier's invoice of a supplier delivery. */
public interface SupplierInvoiceService {

    /**
     * Records the invoice, or replaces the one recorded; Owner or the store's Branch Manager, at any status of the
     * delivery. What looks wrong comes back as warnings; the invoice is saved all the same.
     */
    SupplierInvoiceResult record(AuthenticatedUser user, long receiptId, SupplierInvoiceRequest request);
}
