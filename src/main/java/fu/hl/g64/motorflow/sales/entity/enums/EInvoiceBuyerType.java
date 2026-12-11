package fu.hl.g64.motorflow.sales.entity.enums;

/**
 * E-invoice export (PM 08/12): COMPANY, the buyer asked for an invoice with their tax code and the order is exported on
 * its own; CONSUMER, the order goes into the store's daily walk-in file with no buyer details; INDIVIDUAL (PM 11/12),
 * the buyer gave their name (personal ID or tax code, address, phone, email optional) and the order is exported on its
 * own.
 */
public enum EInvoiceBuyerType {
    COMPANY,
    CONSUMER,
    INDIVIDUAL
}
