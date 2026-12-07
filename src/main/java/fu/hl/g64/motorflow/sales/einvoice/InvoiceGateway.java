package fu.hl.g64.motorflow.sales.einvoice;

/**
 * HKD item 2c: where MotoFlow issues the invoice of a completed sales order. In this release the only implementation is
 * {@link SimulatedInvoiceGateway}; item 2d adds MISA meInvoice without changing the callers.
 */
public interface InvoiceGateway {

    /**
     * Issues the invoice and returns its symbol, number and codes.
     *
     * @throws InvoiceIssueException when the data is refused; nothing is issued
     */
    InvoiceIssueResult issue(InvoiceIssueRequest request);
}
