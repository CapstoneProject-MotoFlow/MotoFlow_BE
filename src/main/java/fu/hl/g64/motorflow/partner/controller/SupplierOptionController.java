package fu.hl.g64.motorflow.partner.controller;

import fu.hl.g64.motorflow.partner.dto.SupplierOption;
import fu.hl.g64.motorflow.partner.service.SupplierService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** The supplier filter of the purchase-order and discrepancy lists: Owner and Branch Manager read the names. */
@Tag(name = "Suppliers", description = "Supplier filter options (Owner and Branch Manager)")
@RestController
@RequestMapping("/api/v1/suppliers/options")
@PreAuthorize("hasAnyRole('OWNER', 'BRANCH_MANAGER')")
@RequiredArgsConstructor
public class SupplierOptionController {

    private final SupplierService supplierService;

    @Operation(summary = "Suppliers by name for a filter, inactive ones included with their status")
    @GetMapping
    public List<SupplierOption> options(@RequestParam(required = false) String q,
                                        @RequestParam(defaultValue = "20") int size) {
        return supplierService.options(q, size);
    }
}
