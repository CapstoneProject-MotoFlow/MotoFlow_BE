package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.sales.dto.SalesOrderDetail;
import fu.hl.g64.motorflow.sales.dto.SalesOrderLineRequest;
import fu.hl.g64.motorflow.sales.dto.SalesOrderRequest;
import fu.hl.g64.motorflow.sales.entity.enums.PriceType;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.List;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.assertBusiness;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Legacy SalesOrderServiceImpl.create test cases outside the Report 5.1 sheet, preserved for regression coverage.
 */
class SalesOrderCreateExtraUnitTest extends SalesOrderUnitTestBase {

    private static SalesOrderLineRequest line(long productId, int quantity) {
        return new SalesOrderLineRequest(productId, quantity);
    }

    private static SalesOrderRequest walkIn(Long storeId, SalesOrderLineRequest... lines) {
        return new SalesOrderRequest(storeId, null, " Anh Nam ", "0909000111", PriceType.RETAIL, null, null,
                List.of(lines), null);
    }

    private static SalesOrderRequest wholesale(String rate, SalesOrderLineRequest... lines) {
        return new SalesOrderRequest(null, 20L, null, null, PriceType.WHOLESALE,
                rate == null ? null : new BigDecimal(rate), null, List.of(lines), null);
    }

    private void assertRefused(AuthenticatedUser seller, SalesOrderRequest request, HttpStatus status, String code) {
        assertBusiness(() -> service.create(seller, request), status, code);
        verify(orderLines, never()).saveAll(any());
        verify(auditLog, never()).save(any());
    }

    @Test
    @DisplayName("Extra N: walk-in name trimmed and phone saved on order")
    void walkInNameTrimmedAndPhonePreserved() {
        SalesOrderDetail order = service.create(manager, walkIn(null, line(OIL, 2), line(FILTER, 1)));

        assertThat(order.id()).isEqualTo(10);
        assertThat(order.status()).isEqualTo(SalesOrderStatus.AWAITING_PICKING);
        assertThat(order.customerName()).isEqualTo("Anh Nam");
        assertThat(order.customerPhone()).isEqualTo("0909000111");
        assertThat(order.total()).isEqualTo(270_000);
    }

    @Test
    @DisplayName("Extra B: wholesale with no discount while no threshold is in effect -> accepted")
    void wholesaleNullDiscountWithoutThreshold() {
        threshold = null;

        SalesOrderDetail order = service.create(manager, wholesale(null, line(OIL, 1)));

        assertThat(order.id()).isEqualTo(10);
        assertThat(order.status()).isEqualTo(SalesOrderStatus.AWAITING_PICKING);
        assertThat(order.priceType()).isEqualTo(PriceType.WHOLESALE);
    }

    @Test
    @DisplayName("Extra A: part 999 does not exist -> MSG57")
    void unknownProductThrowsMsg57() {
        assertRefused(manager, walkIn(null, line(999, 1)), HttpStatus.BAD_REQUEST, "MSG57");
    }

    @Test
    @DisplayName("Extra N: Branch Manager names their own store 2 -> accepted")
    void managerPassesOwnStoreId() {
        SalesOrderDetail order = service.create(manager, walkIn(2L, line(OIL, 1)));

        assertThat(order.id()).isEqualTo(10);
        assertThat(order.storeId()).isEqualTo(2);
    }

    @Test
    @DisplayName("Extra B: wholesale 100%, unit price 0 -> MSG162")
    void wholesaleHundredPercentWithThreshold() {
        assertRefused(manager, wholesale("100", line(OIL, 1)), HttpStatus.BAD_REQUEST, "MSG162");
    }

    @Test
    @DisplayName("Extra B: wholesale 100% while no threshold is in effect -> MSG163")
    void wholesaleHundredPercentWithoutThreshold() {
        threshold = null;

        assertRefused(manager, wholesale("100", line(OIL, 1)), HttpStatus.BAD_REQUEST, "MSG163");
    }

    @Test
    @DisplayName("Extra A: walk-in, no oil sellable -> MSG332")
    void walkInZeroSellableThrowsMsg332() {
        sellable.put(OIL, 0);

        assertRefused(manager, walkIn(null, line(OIL, 2)), HttpStatus.CONFLICT, "MSG332");
    }
}
