package fu.hl.g64.motorflow.account.dto;

import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.entity.enums.AccountStatus;
import fu.hl.g64.motorflow.account.entity.enums.PermissionCode;
import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.store.entity.Store;

import java.time.LocalDateTime;
import java.util.Set;

/** Own account details for the profile page, never exposing password hashes or Admin-only session metadata. */
public record AccountProfileResponse(long id, String username, String fullName, String phone, String email, Role role,
                                     Long storeId, String storeName, boolean central, AccountStatus status,
                                     AccountState state, Set<PermissionCode> permissions, boolean mustChangePassword,
                                     LocalDateTime lastLoginAt, LocalDateTime createdAt) {

    public static AccountProfileResponse from(UserAccount account, Store store, LocalDateTime now) {
        AccountState state = account.isLockedByAdmin() ? AccountState.LOCKED
                : account.isTemporarilyLocked(now) ? AccountState.TEMPORARILY_LOCKED
                : AccountState.ACTIVE;
        boolean central = account.getRole() == Role.BRANCH_MANAGER && store != null && store.isCentral();
        return new AccountProfileResponse(account.getId(), account.getUsername(), account.getFullName(),
                account.getPhone(), account.getEmail(), account.getRole(), account.getStoreId(),
                store == null ? null : store.getStoreName(), central, account.getStatus(), state,
                account.permissions(), account.isMustChangePassword(), account.getLastLoginAt(),
                account.getCreatedAt());
    }
}
