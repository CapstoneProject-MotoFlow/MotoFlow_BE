package fu.hl.g64.motorflow.sales.controller;

import fu.hl.g64.motorflow.sales.dto.EInvoiceBatchData;
import fu.hl.g64.motorflow.sales.dto.EInvoiceBatchRequest;
import fu.hl.g64.motorflow.sales.service.EInvoiceBatchService;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "E-invoice batches", description = "E-invoice export (PM 08/12), walk-in customers: the completed orders "
        + "of a store and days that the seller ticked, whose buyers gave no details, go into one file, for the "
        + "accountant to issue their e-invoices on MISA meInvoice with no buyer; the FE builds the Excel file. Each "
        + "order goes into one batch only and is marked \"Đã xuất HĐĐT\". Owner or the store's Branch Manager only "
        + "(403 MSG05 for Staff and another store's manager).")
@RestController
@RequestMapping("/api/v1/einvoice-batches")
@PreAuthorize("hasAnyRole('OWNER', 'BRANCH_MANAGER')")
@RequiredArgsConstructor
public class EInvoiceBatchController {

    private final EInvoiceBatchService batches;

    @Operation(summary = "Put the walk-in orders the seller ticked into a new batch",
            description = "Takes, among orderIds, the store's completed orders of the days given (at most 31, MSG264; "
                    + "none before the start of the e-invoice list) that were not exported, have no correction "
                    + "waiting and something left after the corrections; other ids are ignored. The ticked orders "
                    + "left out are listed in skipped (ALREADY_EXPORTED, OPEN_CORRECTION, NOTHING_LEFT). MSG380 when "
                    + "there is no order to take; no batch is kept then. MSG52 for an unknown store.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public EInvoiceBatchData create(@AuthenticationPrincipal AuthenticatedUser seller,
                                    @Valid @RequestBody EInvoiceBatchRequest request) {
        return batches.create(seller, request);
    }

    @Operation(summary = "A batch as it stands now, to download its file again",
            description = "The orders of the batch with their lines after the applied corrections; an order that "
                    + "moved to an invoice with the buyer's tax code has switchedToCompanyAt, one corrected after its "
                    + "last export correctedAfterExport. MSG384 for an unknown batch.")
    @GetMapping("/{id}")
    public EInvoiceBatchData get(@AuthenticationPrincipal AuthenticatedUser seller, @PathVariable long id) {
        return batches.get(seller, id);
    }
}
