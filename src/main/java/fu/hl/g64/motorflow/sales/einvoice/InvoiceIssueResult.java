package fu.hl.g64.motorflow.sales.einvoice;

import java.time.LocalDateTime;

/** HKD item 2c: what the gateway returns for an invoice it issued. */
public record InvoiceIssueResult(String provider, String symbol, int number, String taxAuthorityCode,
                                 String lookupCode, LocalDateTime issuedAt) {
}
