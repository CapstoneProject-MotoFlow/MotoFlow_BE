package fu.hl.g64.motorflow.sales.dto;

import java.time.LocalDateTime;

/**
 * HKD item 2a: the invoice number now on the order, with who entered it and when. {@code warning} holds MSG372 when
 * another order of the store completed in the same year already carries the number; it is saved all the same.
 */
public record InvoiceNumberResponse(long orderId, String invoiceNumber, String recordedBy, LocalDateTime recordedAt,
                                    String warning) {
}
