package fu.hl.g64.motorflow.support.unit;

import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.Store;
import fu.hl.g64.motorflow.store.entity.enums.StoreStatus;
import org.assertj.core.api.ThrowableAssert;
import org.springframework.http.HttpStatus;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** Report 5.1 sheet unit tests: fixed system clock 2026-11-27 10:00 and plain entity helpers. */
public final class SheetFixtures {

    public static final LocalDate TODAY = LocalDate.of(2026, 11, 27);
    public static final LocalDateTime NOW = TODAY.atTime(10, 0);
    public static final Clock CLOCK = Clock.fixed(NOW.atZone(UnitFixtures.ZONE).toInstant(), UnitFixtures.ZONE);

    private SheetFixtures() {
    }

    public static <T> T with(T entity, String field, Object value) {
        return UnitFixtures.with(entity, field, value);
    }

    public static <T> T withId(T entity, long id) {
        return UnitFixtures.withId(entity, id);
    }

    public static AuthenticatedUser auth(long id, Role role, Long storeId) {
        return UnitFixtures.auth(id, role, storeId);
    }

    public static Store store(long id, StoreStatus status, boolean central) {
        Store store = withId(Store.create("Store " + id, "Address " + id, null, central, NOW), id);
        return with(store, "status", status);
    }

    public static Product product(long id, String sku, ProductStatus status) {
        Product part = withId(Product.create(sku, "Part " + sku, 1L, null, null, "cai", null, 1L, NOW), id);
        return with(part, "status", status);
    }

    public static UserAccount account(long id, Role role, Long storeId) {
        return withId(UserAccount.create("user" + id, "hash", "User " + id, role, storeId, 1L, NOW), id);
    }

    public static void assertBusiness(ThrowableAssert.ThrowingCallable call, HttpStatus status, String code) {
        UnitFixtures.assertBusiness(call, status, code);
    }
}
