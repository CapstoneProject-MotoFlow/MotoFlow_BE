package fu.hl.g64.motorflow.account.controller;

import fu.hl.g64.motorflow.account.dto.AccountProfileResponse;
import fu.hl.g64.motorflow.account.service.AccountService;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Account Profile", description = "Own account profile for any signed-in user")
@RestController
@RequestMapping("/api/v1/accounts/me")
@PreAuthorize("hasAnyRole('ADMIN', 'OWNER', 'BRANCH_MANAGER', 'STAFF')")
@RequiredArgsConstructor
public class AccountProfileController {

    private final AccountService accountService;

    @Operation(summary = "Signed-in user's own account details, contact info, status and store")
    @GetMapping
    public AccountProfileResponse me(@AuthenticationPrincipal AuthenticatedUser user) {
        return accountService.getOwnProfile(user);
    }
}
