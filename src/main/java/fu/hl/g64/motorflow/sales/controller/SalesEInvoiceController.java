package fu.hl.g64.motorflow.sales.controller;

import fu.hl.g64.motorflow.sales.dto.SalesEInvoiceRequest;
import fu.hl.g64.motorflow.sales.dto.SalesEInvoiceResponse;
import fu.hl.g64.motorflow.sales.service.SalesEInvoiceService;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Sales order e-invoice", description = "HKD item 2c: the invoice of a completed order, issued through the "
        + "e-invoice gateway when the seller presses \"Phát hành hóa đơn\". In this release the gateway is a "
        + "simulator: its invoices have no legal value. Completing an order never issues one by itself.")
@RestController
@RequestMapping("/api/v1/sales-orders")
@PreAuthorize("hasAnyRole('OWNER', 'BRANCH_MANAGER')")
@RequiredArgsConstructor
public class SalesEInvoiceController {

    private final SalesEInvoiceService einvoices;

    @Operation(summary = "Issue the invoice of a completed order",
            description = "Owner or the store's Branch Manager (MSG05 otherwise). Only a COMPLETED order (MSG373) with "
                    + "no invoice number yet, typed or issued (MSG378). buyerOnInvoice true names the customer (name, "
                    + "address, tax code); false or left out issues it to \"Bán cho người tiêu dùng\". The gateway is "
                    + "called at once: on success the symbol, the 8-digit number and the codes are saved and the "
                    + "number becomes the order's invoice number; when it refuses the data (no household tax code, a "
                    + "buyer tax code that is not 10 or 13 digits) MSG379 tells why and nothing is saved.")
    @PostMapping("/{id}/einvoice")
    public SalesEInvoiceResponse issue(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id,
                                       @RequestBody(required = false) SalesEInvoiceRequest request) {
        return einvoices.issue(user, id, request);
    }

    @Operation(summary = "The invoice issued for the order, for the \"Xem hóa đơn\" page",
            description = "Owner or the store's Branch Manager. 404 (MSG156) while the order has no issued invoice.")
    @GetMapping("/{id}/einvoice")
    public SalesEInvoiceResponse get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable long id) {
        return einvoices.get(user, id);
    }
}
