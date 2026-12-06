package fu.hl.g64.motorflow.sales.controller;

import fu.hl.g64.motorflow.sales.dto.InvoiceNumberRequest;
import fu.hl.g64.motorflow.sales.dto.InvoiceNumberResponse;
import fu.hl.g64.motorflow.sales.service.SalesInvoiceService;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Sales order invoice", description = "HKD item 2a: the number of the invoice the store issued for a "
        + "completed order. GET /api/v1/sales-orders?invoiceMissing=true lists the orders still without one.")
@RestController
@RequestMapping("/api/v1/sales-orders")
@RequiredArgsConstructor
public class SalesInvoiceController {

    private final SalesInvoiceService invoices;

    @Operation(summary = "Set or change the invoice number of a completed order",
            description = "Owner or the store's Branch Manager (403 MSG05 for Staff and another store's manager). "
                    + "Only a COMPLETED order (MSG373). The number is trimmed and has 1-20 characters. When another "
                    + "order of the store completed in the same year already has it, the number is saved and "
                    + "warning holds MSG372. Sending the number already saved changes nothing. A number can be "
                    + "changed, not removed.")
    @PreAuthorize("hasAnyRole('OWNER', 'BRANCH_MANAGER')")
    @PutMapping("/{id}/invoice")
    public InvoiceNumberResponse record(@AuthenticationPrincipal AuthenticatedUser seller, @PathVariable long id,
                                        @Valid @RequestBody InvoiceNumberRequest request) {
        return invoices.record(seller, id, request);
    }
}
