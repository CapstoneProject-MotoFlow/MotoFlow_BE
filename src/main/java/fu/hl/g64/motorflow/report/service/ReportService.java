package fu.hl.g64.motorflow.report.service;

import fu.hl.g64.motorflow.report.dto.EInvoiceReport;
import fu.hl.g64.motorflow.report.dto.EstimatedTaxReport;
import fu.hl.g64.motorflow.report.dto.GrossMarginReport;
import fu.hl.g64.motorflow.report.dto.MarginGrouping;
import fu.hl.g64.motorflow.report.dto.ReportGrouping;
import fu.hl.g64.motorflow.report.dto.SalesCollectionReport;
import fu.hl.g64.motorflow.security.AuthenticatedUser;

import java.time.LocalDate;

public interface ReportService {

    /** UC-87: sales and money collected of a period, by day or month and by store. */
    SalesCollectionReport salesCollection(AuthenticatedUser user, Long storeId, LocalDate from, LocalDate to,
                                          ReportGrouping groupBy);

    /** UC-102 (Owner): revenue, cost of goods sold and gross margin by store, category or part. */
    GrossMarginReport grossMargin(AuthenticatedUser user, Long storeId, Long categoryId, Long productId,
                                  LocalDate from, LocalDate to, MarginGrouping groupBy);

    /** UC-89 (Owner): the period's figures as an Excel workbook for the accountant. */
    ExportedFile accountingExport(AuthenticatedUser user, Long storeId, LocalDate from, LocalDate to);

    /**
     * HKD item 7 (Owner): the household's estimated VAT and PIT of a year, the current one when {@code year} is null.
     * MSG374 for a year to come or one without tax rules in the configuration.
     */
    EstimatedTaxReport estimatedTax(Integer year);

    /**
     * E-invoice export (PM 08/12), Owner and Branch Managers: the completed orders of the days chosen (today by
     * default, at most 31 days, MSG264) and whether their e-invoice data was exported; {@code exported} keeps only
     * those exported (true) or not (false).
     */
    EInvoiceReport einvoices(AuthenticatedUser user, Long storeId, LocalDate from, LocalDate to, Boolean exported);

    record ExportedFile(String fileName, byte[] content) {
    }
}
