package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.sales.dto.ConfirmSalesOrderRequest;
import fu.hl.g64.motorflow.sales.dto.SalesOrderDetail;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.SalesOrderLine;
import fu.hl.g64.motorflow.sales.entity.enums.PriceType;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.sales.helper.SalesOrderHistory;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.List;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.with;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Legacy SalesOrderServiceImpl.confirm test cases outside the Report 5.1 sheet, preserved for regression coverage.
 */
class SalesOrderConfirmExtraUnitTest extends SalesOrderUnitTestBase {

    private SalesOrder order;
    private SalesOrderLine oil, filter;

    @BeforeEach
    void data() {
        retailPrices.put(FILTER, 50_000L);
        with(parts.get(OIL), "movingAvgCost", new BigDecimal("60000"));
        with(parts.get(FILTER), "movingAvgCost", new BigDecimal("30000"));
        order = picked(PriceType.RETAIL, BigDecimal.ZERO.setScale(2));
    }

    private SalesOrder picked(PriceType type, BigDecimal rate) {
        saved.clear();
        lines.clear();
        history.clear();
        SalesOrder found = withId(SalesOrder.create(2, new SalesOrder.Customer(null, "Anh Nam", null, null), type,
                rate, null, 5, NOW.minusHours(2)), 10);
        found.picked(NOW.minusHours(1));
        saved.put(10L, found);
        long price = rate.signum() == 0 ? 100_000 : 95_000;
        oil = withId(SalesOrderLine.create(10, 1, OIL, 2, 100_000, price), 1);
        oil.recordPicked(2);
        filter = withId(SalesOrderLine.create(10, 2, FILTER, 1, 50_000, 50_000), 2);
        filter.recordPicked(1);
        lines.addAll(List.of(oil, filter));
        history.add(withId(AuditLog.record(SalesOrderHistory.ENTITY, 10L, SalesOrderHistory.CREATED, 5L, null, null,
                SalesOrderHistory.snapshot(1, null, found, lines), NOW.minusHours(2)), 900));
        with(this, "nextOrder", 11L);
        return found;
    }

    private void confirmedBefore() {
        oil.deliver(2);
        filter.deliver(1);
        order.confirm(5, NOW.minusMinutes(30));
    }

    private static ConfirmSalesOrderRequest.Line line(long productId, int delivered) {
        return new ConfirmSalesOrderRequest.Line(productId, delivered, null);
    }

    private static ConfirmSalesOrderRequest request(ConfirmSalesOrderRequest.Line... lines) {
        return new ConfirmSalesOrderRequest(1, true, List.of(lines));
    }

    private static ConfirmSalesOrderRequest asPicked() {
        return request(line(OIL, 2), line(FILTER, 1));
    }

    private static SalesOrderDetail.Line row(SalesOrderDetail detail, long productId) {
        return detail.lines().stream().filter(l -> l.productId() == productId).findFirst().orElseThrow();
    }

    private SalesOrderDetail confirm(AuthenticatedUser seller, ConfirmSalesOrderRequest request) {
        SalesOrderDetail detail = service.confirm(seller, 10, request);
        assertThat(detail.id()).isEqualTo(10);
        assertThat(detail.status()).isEqualTo(SalesOrderStatus.CONFIRMED);
        return detail;
    }

    private void assertRefused(AuthenticatedUser seller, ConfirmSalesOrderRequest request, HttpStatus status,
                               String code) {
        assertBusiness(() -> service.confirm(seller, 10, request), status, code);
        verify(warehouseTasks, never()).confirmResult(any(), any(), anyLong());
        verify(auditLog, never()).save(any());
    }

    @Test
    @DisplayName("Extra N: Owner confirms")
    void ownerConfirms() {
        SalesOrderDetail detail = confirm(owner, asPicked());

        assertThat(detail.confirmedById()).isEqualTo(1L);
    }

    @Test
    @DisplayName("Extra N: already CONFIRMED with the same quantities -> unchanged, version 1")
    void alreadyConfirmedSameQuantitiesNoOp() {
        confirmedBefore();

        SalesOrderDetail detail = confirm(manager, asPicked());

        assertThat(detail.version()).isEqualTo(1);
        verify(warehouseTasks, never()).confirmResult(any(), any(), anyLong());
        verify(auditLog, never()).save(any());
    }

    @Test
    @DisplayName("Extra A: order 10 does not exist -> MSG156")
    void orderNotFoundThrowsMsg156() {
        saved.clear();

        assertRefused(manager, asPicked(), HttpStatus.NOT_FOUND, "MSG156");
    }

    @Test
    @DisplayName("Extra N: minimum margin raised to 100% above the order total (BM) -> MSG172")
    void managerIsRefusedBelowTheMinimumMargin() {
        margin = new BigDecimal("100");

        assertRefused(manager, asPicked(), HttpStatus.BAD_REQUEST, "MSG172");
    }

    @Test
    @DisplayName("Extra N: the same for Owner -> MSG173 with the amount")
    void ownerIsRefusedBelowTheMinimumMargin() {
        margin = new BigDecimal("100");

        assertRefused(owner, asPicked(), HttpStatus.BAD_REQUEST, "MSG173");
    }

    @Test
    @DisplayName("Extra B: oil delivered 0 -> CONFIRMED")
    void zeroDeliveredOnOneLineAllowed() {
        SalesOrderDetail detail = confirm(manager, request(line(OIL, 0), line(FILTER, 1)));

        assertThat(row(detail, OIL).deliveredQty()).isZero();
    }

    @Test
    @DisplayName("Extra B: sellable matches delivered exactly -> CONFIRMED")
    void sellableMatchesDeliveredExactly() {
        sellable.put(OIL, 2);
        sellable.put(FILTER, 1);

        SalesOrderDetail detail = confirm(manager, asPicked());

        assertThat(row(detail, OIL).deliveredQty()).isEqualTo(2);
        assertThat(row(detail, FILTER).deliveredQty()).isEqualTo(1);
    }

    @Test
    @DisplayName("Extra N: confirmed again with oil 1 instead of 2 -> version 2 at today's price")
    void reconfirmWithReducedQtyCreatesVersion2() {
        confirmedBefore();

        SalesOrderDetail detail = confirm(manager, request(line(OIL, 1), line(FILTER, 1)));

        assertThat(detail.version()).isEqualTo(2);
        assertThat(row(detail, OIL).deliveredQty()).isEqualTo(1);
        assertThat(row(detail, OIL).actualUnitPrice()).isEqualTo(110_000);
    }

    @Test
    @DisplayName("Extra A: Staff 8 of store 2 is not a seller -> MSG05")
    void staffCannotConfirmThrowsMsg05() {
        assertRefused(auth(8, Role.STAFF, 2L), asPicked(), HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("Extra A: order 10 is still a draft -> MSG156")
    void draftOrderThrowsMsg156() {
        saved.put(10L, withId(SalesOrder.createDraft(2, new SalesOrder.Customer(null, null, null, null),
                PriceType.RETAIL, BigDecimal.ZERO.setScale(2), null, 5, NOW), 10));

        assertRefused(manager, asPicked(), HttpStatus.NOT_FOUND, "MSG156");
    }

    @Test
    @DisplayName("Extra A: oil listed twice -> MSG166 for row 2")
    void duplicateLineThrowsMsg166() {
        assertRefused(manager, request(line(OIL, 2), line(OIL, 1)), HttpStatus.BAD_REQUEST, "MSG166");
    }

    @Test
    @DisplayName("Extra B: filter has no moving average cost yet -> CONFIRMED")
    void missingMovingAvgCostAllowed() {
        with(parts.get(FILTER), "movingAvgCost", null);

        SalesOrderDetail detail = confirm(manager, asPicked());

        assertThat(row(detail, FILTER).deliveredQty()).isEqualTo(1);
    }

    @Test
    @DisplayName("Extra N: oil delivered 1 of 2, customer gives up the other -> version 2, no waiting order")
    void shortDeliveryWithoutWaitForShortDoesNotSplit() {
        SalesOrderDetail detail = confirm(manager, request(line(OIL, 1), line(FILTER, 1)));

        assertThat(detail.version()).isEqualTo(2);
        assertThat(row(detail, OIL).requestedQty()).isEqualTo(2);
        assertThat(row(detail, OIL).deliveredQty()).isEqualTo(1);
        assertThat(detail.split()).isNull();
        assertThat(saved.get(11L)).isNull();
    }

    @Test
    @DisplayName("Extra B: filter delivered 0 of 1, customer gives it up -> line stays at 0")
    void zeroDeliveryWithoutWaitForShortKeepsLine() {
        SalesOrderDetail detail = confirm(manager, request(line(OIL, 2), line(FILTER, 0)));

        assertThat(row(detail, FILTER).requestedQty()).isEqualTo(1);
        assertThat(row(detail, FILTER).deliveredQty()).isZero();
        assertThat(detail.split()).isNull();
        assertThat(saved.get(11L)).isNull();
    }
}
