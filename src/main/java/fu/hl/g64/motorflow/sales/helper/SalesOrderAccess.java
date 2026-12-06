package fu.hl.g64.motorflow.sales.helper;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import org.springframework.http.HttpStatus;

import java.util.Objects;

/** Who may act on a sales order as its seller. */
public final class SalesOrderAccess {

    private SalesOrderAccess() {
    }

    /** Owner, or the Branch Manager of the order's store (BR-03, BR-46). */
    public static boolean isSeller(AuthenticatedUser user, SalesOrder order) {
        return user.role() == Role.OWNER
                || (user.role() == Role.BRANCH_MANAGER && Objects.equals(user.storeId(), order.getStoreId()));
    }

    /** As {@link #isSeller}; anyone else gets MSG05. */
    public static void requireSeller(AuthenticatedUser user, SalesOrder order) {
        if (!isSeller(user, order)) {
            throw new BusinessException(HttpStatus.FORBIDDEN, "MSG05");
        }
    }
}
