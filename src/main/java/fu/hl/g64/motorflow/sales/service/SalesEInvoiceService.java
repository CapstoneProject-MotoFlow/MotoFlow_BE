package fu.hl.g64.motorflow.sales.service;

import fu.hl.g64.motorflow.sales.dto.SalesEInvoiceRequest;
import fu.hl.g64.motorflow.sales.dto.SalesEInvoiceResponse;
import fu.hl.g64.motorflow.security.AuthenticatedUser;

/** HKD item 2c: the invoice of a completed sales order, issued through the e-invoice gateway at a press of a button. */
public interface SalesEInvoiceService {

    /** Issues the invoice of a completed order that has no invoice number yet; Owner or the store's Branch Manager. */
    SalesEInvoiceResponse issue(AuthenticatedUser user, long orderId, SalesEInvoiceRequest request);

    /** The invoice issued for the order. */
    SalesEInvoiceResponse get(AuthenticatedUser user, long orderId);
}
