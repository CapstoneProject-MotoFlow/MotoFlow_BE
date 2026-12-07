package fu.hl.g64.motorflow.sales.einvoice;

/** HKD item 2c: the gateway refused the invoice; {@code getMessage()} is the reason, in Vietnamese, for MSG379. */
public class InvoiceIssueException extends RuntimeException {

    public InvoiceIssueException(String reason) {
        super(reason);
    }
}
