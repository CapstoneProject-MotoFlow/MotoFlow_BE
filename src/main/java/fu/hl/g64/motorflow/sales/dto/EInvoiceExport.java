package fu.hl.g64.motorflow.sales.dto;

import java.util.List;

/**
 * E-invoice export (PM 08/12): the answer of an export. {@code counted} is false when nothing changed since the last
 * export, so the file is only downloaded again and nothing is recorded. {@code changedFields} names the buyer details
 * that changed (name, taxCode, address, contact, phone, email). {@code causes} says why an order exported before was
 * exported again: BUYER_CHANGED, TYPE_CHANGED (between COMPANY and INDIVIDUAL, PM 11/12), CORRECTED (a correction
 * applied after the last export), MOVED_FROM_BATCH (it left its walk-in batch); empty on the first export. {@code warning} holds MSG381 when a walk-in order leaves its batch,
 * so the seller tells the accountant about an invoice they may have issued already.
 */
public record EInvoiceExport(EInvoiceData data, boolean counted, List<String> changedFields, List<String> causes,
                             String warning) {
}
