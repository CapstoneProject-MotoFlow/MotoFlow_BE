package fu.hl.g64.motorflow.sales.service;

import fu.hl.g64.motorflow.sales.dto.InvoiceNumberRequest;
import fu.hl.g64.motorflow.sales.dto.InvoiceNumberResponse;
import fu.hl.g64.motorflow.security.AuthenticatedUser;

/** HKD item 2a: the number of the invoice issued for a completed sales order. */
public interface SalesInvoiceService {

    /** Sets or changes the invoice number of a completed order; Owner or the store's Branch Manager. */
    InvoiceNumberResponse record(AuthenticatedUser seller, long orderId, InvoiceNumberRequest request);
}
