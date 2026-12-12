package fu.hl.g64.motorflow.document.dto;

import java.time.LocalDate;

/**
 * Filters of UC-78, all optional. {@code q}: the document number ("#15", "15", or with its prefix "SO-12", "PN-0015",
 * "DC-0002", "DCH-0003"; a known prefix narrows the search to that type) or part of the customer or supplier name
 * (screen 11.1.1); {@code number}: the document number only, with or without its prefix, kept for older callers;
 * {@code from} and {@code to}: the document date, both days included; {@code storeId}: Owner only, a Branch Manager
 * always sees their own store.
 */
public record DocumentSearch(DocumentType type, String q, String number, LocalDate from, LocalDate to, Long storeId) {
}
