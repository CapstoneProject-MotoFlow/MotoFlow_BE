package fu.hl.g64.motorflow.sales.controller;

import fu.hl.g64.motorflow.sales.dto.EInvoiceBuyerRequest;
import fu.hl.g64.motorflow.sales.dto.EInvoiceData;
import fu.hl.g64.motorflow.sales.dto.EInvoiceExport;
import fu.hl.g64.motorflow.sales.dto.EInvoiceIndividualRequest;
import fu.hl.g64.motorflow.sales.service.EInvoiceService;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Sales order e-invoice", description = "E-invoice export (PM 08/12): MotoFlow issues no e-invoice and "
        + "keeps no invoice number. The household's accountant issues the invoices on MISA meInvoice from the data "
        + "exported here; the FE builds the Excel file. An exported order is marked \"Đã xuất HĐĐT\"; its status stays "
        + "COMPLETED. Owner or the store's Branch Manager only (403 MSG05 for Staff and another store's manager).")
@RestController
@RequestMapping("/api/v1/sales-orders")
@PreAuthorize("hasAnyRole('OWNER', 'BRANCH_MANAGER')")
@RequiredArgsConstructor
public class SalesOrderEInvoiceController {

    private final EInvoiceService einvoices;

    @Operation(summary = "The e-invoice data of a completed order",
            description = "Seller, buyer (saved, or prefilled from the customer profile or the order), payment method "
                    + "(TM, CK, TM/CK), lines after applied corrections, total, exports so far "
                    + "and whether a correction waits (openCorrection) or came after the last export "
                    + "(correctedAfterExport). MSG378 before completion. Records nothing.")
    @GetMapping("/{id}/einvoice")
    public EInvoiceData get(@AuthenticationPrincipal AuthenticatedUser seller, @PathVariable long id) {
        return einvoices.get(seller, id);
    }

    @Operation(summary = "Export a completed order whose buyer gave a tax code",
            description = "The buyer's name, tax code (10 digits, 13 for a branch, or a 12-digit personal number) "
                    + "and address are required. First export, export again after a change or a correction "
                    + "applied since the last export, change from an individual buyer (TYPE_CHANGED), or move of a "
                    + "walk-in order out of its batch (warning MSG381). "
                    + "When nothing changed, counted is false and nothing is recorded. MSG378 before completion, "
                    + "MSG379 while a correction waits, MSG382 when nothing is left to invoice.")
    @PutMapping("/{id}/einvoice")
    public EInvoiceExport exportToCompany(@AuthenticationPrincipal AuthenticatedUser seller, @PathVariable long id,
                                          @Valid @RequestBody EInvoiceBuyerRequest request) {
        return einvoices.exportToCompany(seller, id, request);
    }

    @Operation(summary = "Export a completed order for an individual buyer who gave their name",
            description = "PM 11/12, tab \"Cá nhân\": exported on its own like an order with a tax code, never in a "
                    + "walk-in batch. Only the name is required; the 12-digit personal identification number or "
                    + "10-digit personal tax code, address, phone and email are optional; no contact. First export, "
                    + "export again after a change or a correction applied since the last export, change from a "
                    + "buyer with a tax code (TYPE_CHANGED), or move of a walk-in order out of its batch (warning "
                    + "MSG381). When nothing changed, counted is false and nothing is recorded. MSG378 before "
                    + "completion, MSG379 while a correction waits, MSG382 when nothing is left to invoice.")
    @PutMapping("/{id}/einvoice/individual")
    public EInvoiceExport exportToIndividual(@AuthenticationPrincipal AuthenticatedUser seller, @PathVariable long id,
                                             @Valid @RequestBody EInvoiceIndividualRequest request) {
        return einvoices.exportToIndividual(seller, id, request);
    }

    @Operation(summary = "Export a walk-in order of a batch again on its own, with no buyer",
            description = "Counted only when a correction was applied after the last export; otherwise counted is "
                    + "false and nothing is recorded. MSG383 for an order in no walk-in batch; MSG378, MSG379, MSG382 "
                    + "as for the export with a buyer.")
    @PostMapping("/{id}/einvoice/consumer-reexport")
    public EInvoiceExport exportAgainAsConsumer(@AuthenticationPrincipal AuthenticatedUser seller,
                                                @PathVariable long id) {
        return einvoices.exportAgainAsConsumer(seller, id);
    }
}
