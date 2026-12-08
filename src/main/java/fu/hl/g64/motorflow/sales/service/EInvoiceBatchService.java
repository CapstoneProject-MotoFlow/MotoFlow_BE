package fu.hl.g64.motorflow.sales.service;

import fu.hl.g64.motorflow.sales.dto.EInvoiceBatchData;
import fu.hl.g64.motorflow.sales.dto.EInvoiceBatchRequest;
import fu.hl.g64.motorflow.security.AuthenticatedUser;

/** E-invoice export (PM 08/12): the walk-in files of a store, by days. */
public interface EInvoiceBatchService {

    EInvoiceBatchData create(AuthenticatedUser seller, EInvoiceBatchRequest request);

    EInvoiceBatchData get(AuthenticatedUser seller, long batchId);
}
