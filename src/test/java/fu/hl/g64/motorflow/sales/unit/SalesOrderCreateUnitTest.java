package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.sales.dto.SalesOrderDetail;
import fu.hl.g64.motorflow.sales.dto.SalesOrderLineRequest;
import fu.hl.g64.motorflow.sales.dto.SalesOrderRequest;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.enums.PriceType;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.sales.helper.SalesOrderHistory;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.enums.StoreStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Report 5.1, sheet SalesOrder.create: SalesOrderServiceImpl.create(seller, request), UTCID01-24.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class SalesOrderCreateUnitTest extends SalesOrderSheetUnitTestBase {

    private static SalesOrderLineRequest line(long productId, int quantity) {
        return new SalesOrderLineRequest(productId, quantity);
    }

    private static SalesOrderRequest req(Long storeId, Long customerId, PriceType priceType, String rate,
                                         LocalDate expectedReadyDate, SalesOrderLineRequest... lines) {
        return new SalesOrderRequest(storeId, customerId, null, null, priceType,
                rate == null ? null : new BigDecimal(rate), null, List.of(lines), expectedReadyDate);
    }

    private static long priceOf(SalesOrderDetail order, long productId) {
        return order.lines().stream().filter(l -> l.productId() == productId).findFirst().orElseThrow()
                .actualUnitPrice();
    }

    private void assertRefused(AuthenticatedUser seller, SalesOrderRequest request, HttpStatus status, String code) {
        assertBusiness(() -> service.create(seller, request), status, code);
        verify(orderLines, never()).saveAll(any());
        verify(auditLog, never()).save(any());
    }

    @Test
    @DisplayName("UTCID01 N: BM at store 2 creates walk-in RETAIL order for P1 x2 -> AWAITING_PICKING, total 200,000")
    void utcid01_bmCreatesWalkInRetailOrder() {
        SalesOrderDetail detail = service.create(manager2,
                req(null, null, PriceType.RETAIL, null, null, line(P1, 2)));

        assertThat(detail.status()).isEqualTo(SalesOrderStatus.AWAITING_PICKING);
        assertThat(detail.storeId()).isEqualTo(2L);
        assertThat(priceOf(detail, P1)).isEqualTo(100_000L);
        assertThat(detail.total()).isEqualTo(200_000L);
        assertThat(saved).hasSize(1);
        assertThat(linesOf(detail.id())).hasSize(1);
        assertThat(history).singleElement().satisfies(step -> {
            assertThat(step.getAction()).isEqualTo(SalesOrderHistory.CREATED);
            assertThat(SalesOrderHistory.version(step)).isEqualTo(1);
        });
        verify(notifications, never()).notifyStoreManagers(anyLong(), anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("UTCID02 N: Owner creates WHOLESALE 10% order at store 2 for C2 -> unit price 90,000, total 180,000")
    void utcid02_ownerCreatesWholesaleOrderAndNotifiesBm() {
        SalesOrderDetail detail = service.create(owner,
                req(2L, C2, PriceType.WHOLESALE, "10.00", null, line(P1, 2)));

        assertThat(detail.status()).isEqualTo(SalesOrderStatus.AWAITING_PICKING);
        assertThat(priceOf(detail, P1)).isEqualTo(90_000L);
        assertThat(detail.total()).isEqualTo(180_000L);
        verify(notifications).notifyStoreManagers(eq(2L), eq("SALES_ORDER_CREATED"), anyString(), anyString(),
                eq(detail.id()));
    }

    @Test
    @DisplayName("UTCID03 B: Owner creates WHOLESALE 19.99% order just below 20% threshold -> 80,010 / total 160,020")
    void utcid03_wholesaleJustBelowThresholdAccepted() {
        SalesOrderDetail detail = service.create(owner,
                req(2L, C2, PriceType.WHOLESALE, "19.99", null, line(P1, 2)));

        assertThat(detail.status()).isEqualTo(SalesOrderStatus.AWAITING_PICKING);
        assertThat(priceOf(detail, P1)).isEqualTo(80_010L);
        assertThat(detail.total()).isEqualTo(160_020L);
        verify(notifications).notifyStoreManagers(eq(2L), eq("SALES_ORDER_CREATED"), anyString(), anyString(),
                eq(detail.id()));
    }

    @Test
    @DisplayName("UTCID04 B: Owner creates WHOLESALE 20.00% order at threshold -> 400 MSG162")
    void utcid04_wholesaleAtThresholdRefused() {
        assertRefused(owner, req(2L, C2, PriceType.WHOLESALE, "20.00", null, line(P1, 2)),
                HttpStatus.BAD_REQUEST, "MSG162");
    }

    @Test
    @DisplayName("UTCID05 A: Owner omits storeId -> 400 MSG157")
    void utcid05_ownerWithoutStoreRefused() {
        assertRefused(owner, req(null, C2, PriceType.WHOLESALE, "0.00", null, line(P1, 2)),
                HttpStatus.BAD_REQUEST, "MSG157");
    }

    @Test
    @DisplayName("UTCID06 A: BM of store 2 creates order for store 3 -> 403 MSG05")
    void utcid06_bmOtherStoreForbidden() {
        assertRefused(manager2, req(3L, null, PriceType.RETAIL, null, null, line(P1, 2)),
                HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID07 A: Owner selects INACTIVE store 3 -> 400 MSG46")
    void utcid07_inactiveStoreRefused() {
        with(store3, "status", StoreStatus.INACTIVE);

        assertRefused(owner, req(3L, null, PriceType.RETAIL, null, null, line(P1, 2)),
                HttpStatus.BAD_REQUEST, "MSG46");
    }

    @Test
    @DisplayName("UTCID08 A: Unknown customerId 999 -> 400 MSG74")
    void utcid08_unknownCustomerRefused() {
        assertRefused(manager2, req(null, 999L, PriceType.RETAIL, null, null, line(P1, 2)),
                HttpStatus.BAD_REQUEST, "MSG74");
    }

    @Test
    @DisplayName("UTCID09 A: RETAIL order with 5.00% discount -> 400 MSG161")
    void utcid09_retailDiscountRefused() {
        assertRefused(manager2, req(null, null, PriceType.RETAIL, "5.00", null, line(P1, 2)),
                HttpStatus.BAD_REQUEST, "MSG161");
    }

    @Test
    @DisplayName("UTCID10 A: Duplicate product P1 across lines -> 400 MSG158")
    void utcid10_duplicateProductRefused() {
        assertRefused(manager2, req(null, null, PriceType.RETAIL, null, null, line(P1, 1), line(P1, 1)),
                HttpStatus.BAD_REQUEST, "MSG158");
    }

    @Test
    @DisplayName("UTCID11 A: Discontinued product P3 -> 400 MSG159")
    void utcid11_discontinuedProductRefused() {
        assertRefused(manager2, req(null, null, PriceType.RETAIL, null, null, line(P3, 1)),
                HttpStatus.BAD_REQUEST, "MSG159");
    }

    @Test
    @DisplayName("UTCID12 A: Product P4 has no retail price in effect -> 400 MSG160")
    void utcid12_missingRetailPriceRefused() {
        assertRefused(manager2, req(null, null, PriceType.RETAIL, null, null, line(P4, 1)),
                HttpStatus.BAD_REQUEST, "MSG160");
    }

    @Test
    @DisplayName("UTCID13 A: WHOLESALE 5.00% when no discount threshold in effect -> 400 MSG163")
    void utcid13_discountWithoutThresholdRefused() {
        threshold = null;

        assertRefused(manager2, req(null, C2, PriceType.WHOLESALE, "5.00", null, line(P1, 2)),
                HttpStatus.BAD_REQUEST, "MSG163");
    }

    @Test
    @DisplayName("UTCID14 A: BM sells below cost + minimum margin -> 400 MSG172 without cost disclosure")
    void utcid14_bmBelowMinimumMarginMsg172() {
        with(parts.get(P1), "movingAvgCost", new BigDecimal("80000"));

        assertRefused(manager2, req(null, C2, PriceType.WHOLESALE, "19.00", null, line(P1, 2)),
                HttpStatus.BAD_REQUEST, "MSG172");
    }

    @Test
    @DisplayName("UTCID15 A: Owner sells below cost + minimum margin -> 400 MSG173 with minimum total")
    void utcid15_ownerBelowMinimumMarginMsg173() {
        with(parts.get(P1), "movingAvgCost", new BigDecimal("80000"));

        assertRefused(owner, req(2L, C2, PriceType.WHOLESALE, "19.00", null, line(P1, 2)),
                HttpStatus.BAD_REQUEST, "MSG173");
    }

    @Test
    @DisplayName("UTCID16 B: Line nowQty=3 exceeds requested quantity=2 -> 400 MSG305")
    void utcid16_nowQtyExceedsQuantityRefused() {
        assertRefused(manager2, req(null, C2, PriceType.WHOLESALE, "0.00", null,
                        new SalesOrderLineRequest(P1, 2, 3, null)),
                HttpStatus.BAD_REQUEST, "MSG305");
    }

    @Test
    @DisplayName("UTCID17 A: Line nowQty=0 and waitForRest=false -> 400 MSG306")
    void utcid17_zeroNowAndNotWaitingRefused() {
        assertRefused(manager2, req(null, C2, PriceType.WHOLESALE, "0.00", null,
                        new SalesOrderLineRequest(P1, 2, 0, false)),
                HttpStatus.BAD_REQUEST, "MSG306");
    }

    @Test
    @DisplayName("UTCID18 A: Walk-in RETAIL asks for 6 while sellable is 5 -> 409 MSG332")
    void utcid18_walkInExceedsSellableRefused() {
        assertRefused(manager2, req(null, null, PriceType.RETAIL, null, null, line(P1, 6)),
                HttpStatus.CONFLICT, "MSG332");
    }

    @Test
    @DisplayName("UTCID19 N: WHOLESALE 7 requested with sellable 5 and waitForRest=true -> split waiting order x2")
    void utcid19_partialStockSplitsWaitingOrder() {
        SalesOrderDetail detail = service.create(manager2, req(null, C2, PriceType.WHOLESALE, "0.00", null,
                new SalesOrderLineRequest(P1, 7, null, true)));

        assertThat(detail.status()).isEqualTo(SalesOrderStatus.AWAITING_PICKING);
        assertThat(detail.lines()).singleElement().satisfies(l -> assertThat(l.requestedQty()).isEqualTo(5));
        assertThat(detail.split()).isNotNull();
        Long waitingId = detail.split().waitingOrderId();
        assertThat(waitingId).isNotNull();
        SalesOrder waiting = saved.get(waitingId);
        assertThat(waiting.getStatus()).isEqualTo(SalesOrderStatus.AWAITING_STOCK);
        assertThat(waiting.getSplitFromOrderId()).isEqualTo(detail.id());
        assertThat(linesOf(waitingId)).singleElement().satisfies(l -> assertThat(l.getRequestedQty()).isEqualTo(2));
    }

    @Test
    @DisplayName("UTCID20 N: WHOLESALE 7 requested with sellable 5 and waitForRest=false -> declined CANCELLED x2")
    void utcid20_partialStockDeclinesRestAsCancelledOrder() {
        SalesOrderDetail detail = service.create(manager2, req(null, C2, PriceType.WHOLESALE, "0.00", null,
                new SalesOrderLineRequest(P1, 7, null, false)));

        assertThat(detail.status()).isEqualTo(SalesOrderStatus.AWAITING_PICKING);
        assertThat(detail.lines()).singleElement().satisfies(l -> assertThat(l.requestedQty()).isEqualTo(5));
        assertThat(detail.split()).isNotNull();
        assertThat(detail.split().declined()).containsExactly(new SalesOrderDetail.Declined(P1, 2));
        Long declinedId = detail.split().declinedOrderId();
        assertThat(declinedId).isNotNull();
        SalesOrder declined = saved.get(declinedId);
        assertThat(declined.getStatus()).isEqualTo(SalesOrderStatus.CANCELLED);
        assertThat(linesOf(declinedId)).singleElement().satisfies(l -> assertThat(l.getRequestedQty()).isEqualTo(2));
    }

    @Test
    @DisplayName("UTCID21 B: Sellable 0 and waitForRest=true -> order itself becomes AWAITING_STOCK without split")
    void utcid21_zeroSellableBecomesWaitingOrderWithoutSplit() {
        sellable.put(P1, 0);

        SalesOrderDetail detail = service.create(manager2, req(null, C2, PriceType.WHOLESALE, "0.00", null,
                new SalesOrderLineRequest(P1, 2, null, true)));

        assertThat(detail.status()).isEqualTo(SalesOrderStatus.AWAITING_STOCK);
        assertThat(detail.lines()).singleElement().satisfies(l -> assertThat(l.requestedQty()).isEqualTo(2));
        assertThat(saved).hasSize(1);
        verify(orders, times(1)).save(any());
    }

    @Test
    @DisplayName("UTCID22 A: Sellable 0 and waitForRest=false -> 409 MSG171")
    void utcid22_zeroSellableNotWaitingRefused() {
        sellable.put(P1, 0);

        assertRefused(manager2, req(null, C2, PriceType.WHOLESALE, "0.00", null,
                        new SalesOrderLineRequest(P1, 2, null, false)),
                HttpStatus.CONFLICT, "MSG171");
    }

    @Test
    @DisplayName("UTCID23 A: Customer C1 RETAIL with nowQty=0 and waitForRest=true -> 400 MSG335")
    void utcid23_retailWaitingWholeLineRefused() {
        assertRefused(manager2, req(null, C1, PriceType.RETAIL, null, null,
                        new SalesOrderLineRequest(P1, 2, 0, true)),
                HttpStatus.BAD_REQUEST, "MSG335");
    }

    @Test
    @DisplayName("UTCID24 A: expectedReadyDate 2026-11-26 before system today 2026-11-27 -> 400 MSG349")
    void utcid24_pastExpectedReadyDateRefused() {
        assertRefused(manager2, req(null, C2, PriceType.WHOLESALE, "0.00", LocalDate.of(2026, 11, 26), line(P1, 2)),
                HttpStatus.BAD_REQUEST, "MSG349");
    }
}
