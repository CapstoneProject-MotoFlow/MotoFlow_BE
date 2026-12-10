package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.sales.dto.ConfirmSalesOrderRequest;
import fu.hl.g64.motorflow.sales.dto.SalesOrderDetail;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.SalesOrderLine;
import fu.hl.g64.motorflow.sales.entity.enums.PriceType;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.sales.helper.SalesOrderHistory;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Report 5.1, sheet SalesOrder.confirm: SalesOrderServiceImpl.confirm(seller, id, request), UTCID01-21.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class SalesOrderConfirmUnitTest extends SalesOrderSheetUnitTestBase {

    private SalesOrder order1;
    private SalesOrderLine lineP1, lineP2;

    @BeforeEach
    void confirmOrderData() {
        sellable.put(P1, 4);
        sellable.put(P2, 2);
        order1 = picked(new SalesOrder.Customer(C2, "C2", "0901000002", "Ha Noi"),
                PriceType.WHOLESALE, BigDecimal.ZERO.setScale(2));
    }

    private SalesOrder picked(SalesOrder.Customer customer, PriceType type, BigDecimal rate) {
        saved.clear();
        lines.clear();
        history.clear();
        nextOrder = 10;
        nextLine = 1;
        nextLog = 1;
        SalesOrder found = withId(SalesOrder.create(2L, customer, type, rate, null, 21L, NOW.minusHours(2)), 1L);
        found.picked(NOW.minusHours(1));
        long p1Actual = rate.signum() == 0 ? 100_000L
                : fu.hl.g64.motorflow.sales.helper.OrderPricing.actualUnitPrice(100_000L, rate);
        long p2Actual = rate.signum() == 0 ? 50_000L
                : fu.hl.g64.motorflow.sales.helper.OrderPricing.actualUnitPrice(50_000L, rate);
        lineP1 = withId(SalesOrderLine.create(1L, 1, P1, 4, 100_000L, p1Actual), 11L);
        lineP1.recordPicked(4);
        lineP2 = withId(SalesOrderLine.create(1L, 2, P2, 2, 50_000L, p2Actual), 12L);
        lineP2.recordPicked(2);
        return registerOrder(found, List.of(lineP1, lineP2));
    }

    private static ConfirmSalesOrderRequest.Line line(long productId, int deliveredQty, Boolean waitForShort) {
        return new ConfirmSalesOrderRequest.Line(productId, deliveredQty, waitForShort);
    }

    private static ConfirmSalesOrderRequest.Line line(long productId, int deliveredQty) {
        return line(productId, deliveredQty, null);
    }

    private static ConfirmSalesOrderRequest req(ConfirmSalesOrderRequest.Line... lines) {
        return new ConfirmSalesOrderRequest(1, true, List.of(lines));
    }

    private static ConfirmSalesOrderRequest asPicked() {
        return req(line(P1, 4), line(P2, 2));
    }

    private static SalesOrderDetail.Line row(SalesOrderDetail detail, long productId) {
        return detail.lines().stream().filter(l -> l.productId() == productId).findFirst().orElseThrow();
    }

    private void assertRefused(AuthenticatedUser seller, ConfirmSalesOrderRequest request, HttpStatus status,
                               String code) {
        assertBusiness(() -> service.confirm(seller, 1L, request), status, code);
    }

    @Test
    @DisplayName("UTCID01 N: Deliver as picked -> CONFIRMED, version 1, total 500,000")
    void utcid01_confirmAsPickedKeepsVersion1() {
        SalesOrderDetail detail = service.confirm(manager2, 1L, asPicked());

        assertThat(detail.id()).isEqualTo(1L);
        assertThat(detail.status()).isEqualTo(SalesOrderStatus.CONFIRMED);
        assertThat(detail.version()).isEqualTo(1);
        assertThat(detail.total()).isEqualTo(500_000L);
        verify(warehouseTasks).confirmResult(manager2, TaskType.PICKING, 1L);
        assertThat(history).noneMatch(step -> SalesOrderHistory.VERSIONED.equals(step.getAction()));
        assertThat(history).anyMatch(step -> SalesOrderHistory.CONFIRMED.equals(step.getAction()));
    }

    @Test
    @DisplayName("UTCID02 N: Deliver P1 x3 with retail price 110,000 -> CONFIRMED version 2, total 430,000")
    void utcid02_shortDeliveryCreatesVersion2AtCurrentPrice() {
        retailPrices.put(P1, 110_000L);

        SalesOrderDetail detail = service.confirm(manager2, 1L, req(line(P1, 3), line(P2, 2)));

        assertThat(detail.status()).isEqualTo(SalesOrderStatus.CONFIRMED);
        assertThat(detail.version()).isEqualTo(2);
        assertThat(detail.total()).isEqualTo(430_000L);
        assertThat(row(detail, P1).actualUnitPrice()).isEqualTo(110_000L);
        assertThat(history).anySatisfy(step -> {
            assertThat(step.getAction()).isEqualTo(SalesOrderHistory.VERSIONED);
            assertThat(step.getNewData()).containsEntry("cause", SalesOrderHistory.CAUSE_DELIVERY);
        });
        assertThat(history).anyMatch(step -> SalesOrderHistory.CONFIRMED.equals(step.getAction()));
    }

    @Test
    @DisplayName("UTCID03 N: Picked P1 2/4 and waitForShort=true -> CONFIRMED version 2 + split waiting order P1 x2")
    void utcid03_shortPickedWithWaitForShortSplitsWaitingOrder() {
        lineP1.recordPicked(2);

        SalesOrderDetail detail = service.confirm(manager2, 1L,
                req(line(P1, 2, true), line(P2, 2, null)));

        assertThat(detail.status()).isEqualTo(SalesOrderStatus.CONFIRMED);
        assertThat(detail.version()).isEqualTo(2);
        assertThat(detail.split()).isNotNull();
        Long waitingId = detail.split().waitingOrderId();
        assertThat(waitingId).isNotNull();
        SalesOrder waiting = saved.get(waitingId);
        assertThat(waiting.getStatus()).isEqualTo(SalesOrderStatus.AWAITING_STOCK);
        assertThat(waiting.getSplitFromOrderId()).isEqualTo(1L);
        assertThat(linesOf(waitingId)).singleElement().satisfies(l -> {
            assertThat(l.getProductId()).isEqualTo(P1);
            assertThat(l.getRequestedQty()).isEqualTo(2);
        });
    }

    @Test
    @DisplayName("UTCID04 A: Walk-in RETAIL asks waitForShort=true on short-picked line -> 400 MSG351")
    void utcid04_walkInWaitForShortRefused() {
        order1 = picked(new SalesOrder.Customer(null, "Khach le", null, null),
                PriceType.RETAIL, BigDecimal.ZERO.setScale(2));
        lineP1.recordPicked(2);

        assertRefused(manager2, req(line(P1, 2, true), line(P2, 2, null)),
                HttpStatus.BAD_REQUEST, "MSG351");
    }

    @Test
    @DisplayName("UTCID05 A: Customer C1 RETAIL delivered 0 on short-picked line with waitForShort=true -> 400 MSG335")
    void utcid05_retailZeroDeliveredWaitForShortRefused() {
        order1 = picked(new SalesOrder.Customer(C1, "C1", "0901000001", "Ha Noi"),
                PriceType.RETAIL, BigDecimal.ZERO.setScale(2));
        lineP1.recordPicked(2);

        assertRefused(manager2, req(line(P1, 0, true), line(P2, 2, null)),
                HttpStatus.BAD_REQUEST, "MSG335");
    }

    @Test
    @DisplayName("UTCID06 A: CONFIRMED order already split waiting order 4 -> waitForShort=true returns 409 MSG353")
    void utcid06_secondShortSplitRefused() {
        lineP1.deliver(4);
        lineP2.deliver(2);
        order1.confirm(21L, NOW.minusMinutes(30));
        Map<String, Object> confirmedData = new LinkedHashMap<>();
        confirmedData.put("version", 1);
        confirmedData.put(SalesOrderHistory.SHORT_WAITING_ORDER, 4L);
        history.add(withId(AuditLog.record(SalesOrderHistory.ENTITY, 1L, SalesOrderHistory.CONFIRMED, 21L, null, null,
                confirmedData, NOW.minusMinutes(30)), nextLog++));

        assertRefused(manager2, req(line(P1, 2, true), line(P2, 1, null)),
                HttpStatus.CONFLICT, "MSG353");
    }

    @Test
    @DisplayName("UTCID07 A: Order 1 is AWAITING_PICKING -> 409 MSG174")
    void utcid07_awaitingPickingRefused() {
        with(order1, "status", SalesOrderStatus.AWAITING_PICKING);

        assertRefused(manager2, asPicked(), HttpStatus.CONFLICT, "MSG174");
    }

    @Test
    @DisplayName("UTCID08 A: Order 1 is AWAITING_STOCK -> 409 MSG308")
    void utcid08_waitingOrderRefused() {
        with(order1, "status", SalesOrderStatus.AWAITING_STOCK);

        assertRefused(manager2, asPicked(), HttpStatus.CONFLICT, "MSG308");
    }

    @Test
    @DisplayName("UTCID09 A: Order 1 is COMPLETED -> 409 MSG164")
    void utcid09_completedOrderRefused() {
        with(order1, "status", SalesOrderStatus.COMPLETED);

        assertRefused(manager2, asPicked(), HttpStatus.CONFLICT, "MSG164");
    }

    @Test
    @DisplayName("UTCID10 A: BM 31 of store 3 confirms store 2 order -> 403 MSG05")
    void utcid10_otherStoreBmForbidden() {
        assertRefused(manager3, asPicked(), HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID11 A: Order 1 is at version 2 while request sends version 1 -> 409 MSG165")
    void utcid11_staleVersionRefused() {
        history.add(withId(AuditLog.record(SalesOrderHistory.ENTITY, 1L, SalesOrderHistory.VERSIONED, 21L, null,
                null, SalesOrderHistory.snapshot(2, null, order1, List.of(lineP1, lineP2)), NOW.minusMinutes(10)),
                nextLog++));

        assertRefused(manager2, asPicked(), HttpStatus.CONFLICT, "MSG165");
    }

    @Test
    @DisplayName("UTCID12 A: Product P3 in request is not on order -> 400 MSG166")
    void utcid12_unknownOrderLineRefused() {
        assertRefused(manager2, req(line(P1, 4), line(P3, 1)), HttpStatus.BAD_REQUEST, "MSG166");
    }

    @Test
    @DisplayName("UTCID13 A: Product P2 missing from request -> 400 MSG167")
    void utcid13_missingOrderLineRefused() {
        assertRefused(manager2, req(line(P1, 4)), HttpStatus.BAD_REQUEST, "MSG167");
    }

    @Test
    @DisplayName("UTCID14 B: P1 deliveredQty 5 exceeds picked 4 -> 400 MSG169")
    void utcid14_deliveredAbovePickedRefused() {
        assertRefused(manager2, req(line(P1, 5), line(P2, 2)), HttpStatus.BAD_REQUEST, "MSG169");
    }

    @Test
    @DisplayName("UTCID15 B: Both P1 and P2 deliveredQty 0 -> 400 MSG170")
    void utcid15_allZeroDeliveredRefused() {
        assertRefused(manager2, req(line(P1, 0), line(P2, 0)), HttpStatus.BAD_REQUEST, "MSG170");
    }

    @Test
    @DisplayName("UTCID16 A: Store 2 only has 3 sellable of P1 while 4 needed -> 409 MSG171, order not confirmed")
    void utcid16_insufficientSellableRefused() {
        sellable.put(P1, 3);

        assertRefused(manager2, asPicked(), HttpStatus.CONFLICT, "MSG171");
        assertThat(order1.getStatus()).isEqualTo(SalesOrderStatus.PICKED);
        verify(warehouseTasks, never()).confirmResult(any(), any(), anyLong());
    }

    @Test
    @DisplayName("UTCID17 A: New version repricing fails when P2 has no retail price in effect -> 400 MSG160")
    void utcid17_newVersionMissingRetailPriceRefused() {
        retailPrices.remove(P2);

        assertRefused(manager2, req(line(P1, 3), line(P2, 2)), HttpStatus.BAD_REQUEST, "MSG160");
    }

    @Test
    @DisplayName("UTCID18 A: WHOLESALE 15% order reprices against lowered 10% threshold -> 400 MSG162")
    void utcid18_newVersionExceedsLoweredThresholdRefused() {
        order1 = picked(new SalesOrder.Customer(C2, "C2", "0901000002", "Ha Noi"),
                PriceType.WHOLESALE, new BigDecimal("15.00"));
        threshold = new BigDecimal("10");

        assertRefused(manager2, req(line(P1, 3), line(P2, 2)), HttpStatus.BAD_REQUEST, "MSG162");
    }

    /** P1 x4 at 85,000 and P2 x2 at 30,000 cost 400,000; the order total is 500,000. */
    private void costAndMargin(String minimumMargin) {
        with(parts.get(P1), "movingAvgCost", new BigDecimal("85000"));
        margin = new BigDecimal(minimumMargin);
    }

    private void assertNotConfirmed() {
        assertThat(order1.getStatus()).isEqualTo(SalesOrderStatus.PICKED);
        verify(warehouseTasks, never()).confirmResult(any(), any(), anyLong());
    }

    @Test
    @DisplayName("UTCID19 A: BM confirms 500,000 below the minimum 520,000 (margin 30%) -> 400 MSG172")
    void utcid19_bmBelowMinimumMarginRefused() {
        costAndMargin("30");

        assertRefused(manager2, asPicked(), HttpStatus.BAD_REQUEST, "MSG172");
        assertNotConfirmed();
    }

    @Test
    @DisplayName("UTCID20 A: Owner confirms 500,000 below the minimum 520,000 (margin 30%) -> 400 MSG173 with 520.000")
    void utcid20_ownerBelowMinimumMarginRefused() {
        costAndMargin("30");

        assertThatThrownBy(() -> service.confirm(owner, 1L, asPicked()))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getCode()).isEqualTo("MSG173");
                    assertThat(e.getArgs()).containsExactly("520.000", "30");
                });
        assertNotConfirmed();
    }

    @Test
    @DisplayName("UTCID21 B: Order total equals the minimum 500,000 (margin 25%) -> CONFIRMED, version 1")
    void utcid21_totalEqualToMinimumMarginConfirmed() {
        costAndMargin("25");

        SalesOrderDetail detail = service.confirm(manager2, 1L, asPicked());

        assertThat(detail.status()).isEqualTo(SalesOrderStatus.CONFIRMED);
        assertThat(detail.version()).isEqualTo(1);
        assertThat(detail.total()).isEqualTo(500_000L);
        verify(warehouseTasks).confirmResult(manager2, TaskType.PICKING, 1L);
        assertThat(history).noneMatch(step -> SalesOrderHistory.VERSIONED.equals(step.getAction()));
        assertThat(history).anyMatch(step -> SalesOrderHistory.CONFIRMED.equals(step.getAction()));
    }
}
