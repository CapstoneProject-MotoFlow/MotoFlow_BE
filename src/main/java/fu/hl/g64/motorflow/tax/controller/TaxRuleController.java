package fu.hl.g64.motorflow.tax.controller;

import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.tax.dto.TaxRulesRequest;
import fu.hl.g64.motorflow.tax.dto.TaxRulesResponse;
import fu.hl.g64.motorflow.tax.service.TaxRuleService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Tax rules", description = "Household tax rules (HKD item 3): VAT rate, provisional PIT rate, yearly "
        + "limits and PIT bands. Admin sets them, Owner views them")
@RestController
@RequestMapping("/api/v1/tax-rules")
@RequiredArgsConstructor
public class TaxRuleController {

    private final TaxRuleService taxRules;

    @Operation(summary = "Tax rules in force, the set waiting for its day and every set")
    @PreAuthorize(TaxRuleAccess.VIEW)
    @GetMapping
    public TaxRulesResponse taxRules() {
        return taxRules.taxRules();
    }

    @Operation(summary = "Save a whole set of tax rules from a day (today or later); MSG385 bands, MSG125 a past day")
    @PreAuthorize(TaxRuleAccess.EDIT)
    @PostMapping
    public TaxRulesResponse setTaxRules(@AuthenticationPrincipal AuthenticatedUser admin,
                                        @Valid @RequestBody TaxRulesRequest request) {
        return taxRules.setTaxRules(admin, request);
    }
}
