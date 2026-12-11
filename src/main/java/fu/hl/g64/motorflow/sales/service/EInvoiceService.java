package fu.hl.g64.motorflow.sales.service;

import fu.hl.g64.motorflow.sales.dto.EInvoiceBuyerRequest;
import fu.hl.g64.motorflow.sales.dto.EInvoiceData;
import fu.hl.g64.motorflow.sales.dto.EInvoiceExport;
import fu.hl.g64.motorflow.sales.dto.EInvoiceIndividualRequest;
import fu.hl.g64.motorflow.security.AuthenticatedUser;

/** E-invoice export of one completed order (PM 08/12); the seller is Owner or the store's Branch Manager. */
public interface EInvoiceService {

    /** The export data of the order as it stands now; nothing is recorded. */
    EInvoiceData get(AuthenticatedUser seller, long orderId);

    /**
     * Exports the order with the buyer who gave a tax code: first time, again, changed from INDIVIDUAL, or moved out of
     * a walk-in batch.
     */
    EInvoiceExport exportToCompany(AuthenticatedUser seller, long orderId, EInvoiceBuyerRequest request);

    /**
     * Exports the order with an individual buyer who gave their name (PM 11/12): first time, again, changed from
     * COMPANY, or moved out of a walk-in batch.
     */
    EInvoiceExport exportToIndividual(AuthenticatedUser seller, long orderId, EInvoiceIndividualRequest request);

    /** Exports a walk-in order of a batch again on its own, still with no buyer. */
    EInvoiceExport exportAgainAsConsumer(AuthenticatedUser seller, long orderId);
}
