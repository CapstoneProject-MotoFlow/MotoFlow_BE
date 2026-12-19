package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.receivable.entity.Payment;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentType;
import fu.hl.g64.motorflow.sales.dto.ReleaseWaitingOrderRequest;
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
import java.time.LocalDate;
import java.util.List;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.TODAY;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Report 5.1, sheet SalesOrder.release: SalesOrderServiceImpl.release(seller, id, request), UTCID01-21.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class SalesOrderReleaseUnitTest extends SalesOrderSheetUnitTestBase {

    private SalesOrder order4;
    private SalesOrderLine line41, line42;

    @BeforeEach
    void waitingOrderData() {
        sellable.put(P1, 4);
        sellable.put(P2, 2);

        order4 = withId(SalesOrder.create(2L, new SalesOrder.Customer(C2, "C2", "0901000002", "Ha Noi"),
                PriceType.WHOLESALE, BigDecimal.ZERO.setScale(2), null, 21L, NOW.minusHours(3)), 4L);
        order4.waitForStock();
        line41 = withId(SalesOrderLine.create(4L, 1, P1, 4, 100_000L, 100_000L), 41L);
        line42 = withId(SalesOrderLine.create(4L, 2, P2, 2, 50_000L, 50_000L), 42L);
        registerOrder(order4, List.of(line41, line42));
    }

    private void addDeposit(long verifiedAmount, long unverifiedAmount, LocalDate expiresOn) {
        order4.setDepositExpiry(expiresOn, NOW.minusDays(1));
        if (verifiedAmount > 0) {
            paid.add(withId(Payment.deposit(4L, verifiedAmount, null, PaymentMethod.CASH, null, true, 21L,
                    NOW.minusDays(1)), nextPayment++));
        }
        if (unverifiedAmount > 0) {
            paid.add(withId(Payment.deposit(4L, unverifiedAmount, null, PaymentMethod.CASH, null, false, 21L,
                    NOW.minusHours(4)), nextPayment++));
        }
    }

    private static ReleaseWaitingOrderRequest.Line line(long lineId, int nowQty) {
        return new ReleaseWaitingOrderRequest.Line(lineId, nowQty);
    }

    private static ReleaseWaitingOrderRequest req(Long depositAmount, ReleaseWaitingOrderRequest.DepositRefund refund,
                                                  ReleaseWaitingOrderRequest.Line... lines) {
        return new ReleaseWaitingOrderRequest(List.of(lines), depositAmount, refund);
    }

    private void assertRefusedNothingSaved(AuthenticatedUser seller, long id, ReleaseWaitingOrderRequest request,
                                           HttpStatus status, String code) {
        assertBusiness(() -> service.release(seller, id, request), status, code);
        verify(orders, never()).save(any());
        verify(orderLines, never()).saveAll(any());
        verify(payments, never()).saveAndFlush(any());
        verify(auditLog, never()).save(any());
    }

    @Test
    @DisplayName("UTCID01 N: Whole release of waiting order 4 -> AWAITING_PICKING, total 500,000, version 2 RELEASE")
    void utcid01_wholeReleaseMovesWaitingOrderToPicking() {
        SalesOrderDetail detail = service.release(manager2, 4L, req(null, null, line(41L, 4), line(42L, 2)));

        assertThat(detail.id()).isEqualTo(4L);
        assertThat(detail.status()).isEqualTo(SalesOrderStatus.AWAITING_PICKING);
        assertThat(detail.total()).isEqualTo(500_000L);
        assertThat(line41.getActualUnitPrice()).isEqualTo(100_000L);
        assertThat(line42.getActualUnitPrice()).isEqualTo(50_000L);
        assertThat(others(4L)).isEmpty();
        assertThat(history).anySatisfy(step -> {
            assertThat(step.getAction()).isEqualTo(SalesOrderHistory.VERSIONED);
            assertThat(SalesOrderHistory.version(step)).isEqualTo(2);
            assertThat(step.getNewData()).containsEntry("cause", SalesOrderHistory.CAUSE_RELEASE);
        });
    }

    @Test
    @DisplayName("UTCID02 N: Partial release P1 x2 -> new order AWAITING_PICKING total 200,000, order 4 keeps P1 x2 & P2 x2")
    void utcid02_partialReleaseSplitsNewOrder() {
        SalesOrderDetail detail = service.release(manager2, 4L, req(null, null, line(41L, 2), line(42L, 0)));

        assertThat(detail.id()).isNotEqualTo(4L);
        assertThat(detail.status()).isEqualTo(SalesOrderStatus.AWAITING_PICKING);
        assertThat(detail.splitFromOrderId()).isEqualTo(4L);
        assertThat(detail.total()).isEqualTo(200_000L);
        assertThat(detail.lines()).singleElement().satisfies(l -> {
            assertThat(l.productId()).isEqualTo(P1);
            assertThat(l.requestedQty()).isEqualTo(2);
        });
        assertThat(line41.getRequestedQty()).isEqualTo(2);
        assertThat(line42.getRequestedQty()).isEqualTo(2);
        assertThat(order4.getStatus()).isEqualTo(SalesOrderStatus.AWAITING_STOCK);
    }

    @Test
    @DisplayName("UTCID03 N: Owner partial release with 300,000 valid deposit -> deposit applied 100,000")
    void utcid03_ownerPartialReleaseAppliesCappedDeposit() {
        addDeposit(300_000L, 0L, TODAY.plusDays(3));

        SalesOrderDetail detail = service.release(owner, 4L, req(null, null, line(41L, 1)));

        assertThat(detail.lines()).singleElement().satisfies(l -> {
            assertThat(l.productId()).isEqualTo(P1);
            assertThat(l.requestedQty()).isEqualTo(1);
        });
        assertThat(detail.money().depositApplied()).isEqualTo(100_000L);
        verify(notifications).notifyStoreManagers(eq(2L), eq("SALES_ORDER_CREATED"), anyString(), anyString(),
                eq(detail.id()));
    }

    @Test
    @DisplayName("UTCID04 A: Partial release requests depositAmount 150,000 > total 100,000 -> 400 MSG327")
    void utcid04_partialReleaseDepositAboveOrderTotalRefused() {
        addDeposit(300_000L, 0L, TODAY.plusDays(3));

        assertRefusedNothingSaved(manager2, 4L, req(150_000L, null, line(41L, 1)),
                HttpStatus.BAD_REQUEST, "MSG327");
    }

    @Test
    @DisplayName("UTCID05 B: Whole release with exact 500,000 deposit -> deposit applied 500,000, no refund")
    void utcid05_wholeReleaseExactDepositNoRefund() {
        addDeposit(500_000L, 0L, TODAY.plusDays(3));

        SalesOrderDetail detail = service.release(manager2, 4L, req(null, null, line(41L, 4), line(42L, 2)));

        assertThat(detail.id()).isEqualTo(4L);
        assertThat(detail.status()).isEqualTo(SalesOrderStatus.AWAITING_PICKING);
        assertThat(detail.money().depositApplied()).isEqualTo(500_000L);
        verify(payments, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("UTCID06 N: Whole release with 600,000 deposit and CASH refund -> applied 500,000, DEPOSIT_REFUND 100,000")
    void utcid06_wholeReleaseSurplusDepositRefunded() {
        addDeposit(600_000L, 0L, TODAY.plusDays(3));
        var refund = new ReleaseWaitingOrderRequest.DepositRefund(PaymentMethod.CASH, null, true);

        SalesOrderDetail detail = service.release(manager2, 4L, req(null, refund, line(41L, 4), line(42L, 2)));

        assertThat(detail.id()).isEqualTo(4L);
        assertThat(detail.status()).isEqualTo(SalesOrderStatus.AWAITING_PICKING);
        assertThat(detail.money().depositApplied()).isEqualTo(500_000L);
        assertThat(paid).anySatisfy(p -> {
            assertThat(p.getSalesOrderId()).isEqualTo(4L);
            assertThat(p.getPaymentType()).isEqualTo(PaymentType.DEPOSIT_REFUND);
            assertThat(p.getPaymentMethod()).isEqualTo(PaymentMethod.CASH);
            assertThat(p.getAmount()).isEqualTo(100_000L);
        });
    }

    @Test
    @DisplayName("UTCID07 A: Whole release with 600,000 deposit and null depositRefund -> 400 MSG328")
    void utcid07_wholeReleaseSurplusMissingRefundRefused() {
        addDeposit(600_000L, 0L, TODAY.plusDays(3));

        assertRefusedNothingSaved(manager2, 4L, req(null, null, line(41L, 4), line(42L, 2)),
                HttpStatus.BAD_REQUEST, "MSG328");
    }

    @Test
    @DisplayName("UTCID08 N: Whole release surplus BANK_TRANSFER refund accepts a blank reference")
    void utcid08_bankRefundWithoutReferenceIsSaved() {
        addDeposit(600_000L, 0L, TODAY.plusDays(3));
        var refund = new ReleaseWaitingOrderRequest.DepositRefund(PaymentMethod.BANK_TRANSFER, "   ", true);

        SalesOrderDetail detail = service.release(manager2, 4L, req(null, refund, line(41L, 4), line(42L, 2)));

        assertThat(detail.status()).isEqualTo(SalesOrderStatus.AWAITING_PICKING);
        assertThat(paid).filteredOn(p -> p.getPaymentType() == PaymentType.DEPOSIT_REFUND)
                .singleElement().satisfies(p -> {
                    assertThat(p.getPaymentMethod()).isEqualTo(PaymentMethod.BANK_TRANSFER);
                    assertThat(p.getTransactionReference()).isNull();
                    assertThat(p.getAmount()).isEqualTo(100_000L);
                });
    }

    @Test
    @DisplayName("UTCID09 A: Whole release while 100,000 deposit is unverified -> 409 MSG325")
    void utcid09_wholeReleaseWithUnverifiedDepositRefused() {
        addDeposit(200_000L, 100_000L, TODAY.plusDays(3));

        assertRefusedNothingSaved(manager2, 4L, req(null, null, line(41L, 4), line(42L, 2)),
                HttpStatus.CONFLICT, "MSG325");
    }

    @Test
    @DisplayName("UTCID10 A: Whole release specifies depositAmount 200,000 != remaining 300,000 -> 400 MSG326")
    void utcid10_wholeReleasePartialDepositAmountRefused() {
        addDeposit(300_000L, 0L, TODAY.plusDays(3));

        assertRefusedNothingSaved(manager2, 4L, req(200_000L, null, line(41L, 4), line(42L, 2)),
                HttpStatus.BAD_REQUEST, "MSG326");
    }

    @Test
    @DisplayName("UTCID11 A: Release with expired deposit due 2026-11-26 -> 409 MSG321")
    void utcid11_expiredDepositRefused() {
        addDeposit(300_000L, 0L, LocalDate.of(2026, 11, 26));

        assertRefusedNothingSaved(manager2, 4L, req(null, null, line(41L, 1)),
                HttpStatus.CONFLICT, "MSG321");
    }

    @Test
    @DisplayName("UTCID12 A: Order 4 is AWAITING_PICKING, not waiting -> 409 MSG307")
    void utcid12_nonWaitingOrderRefused() {
        with(order4, "status", SalesOrderStatus.AWAITING_PICKING);

        assertRefusedNothingSaved(manager2, 4L, req(null, null, line(41L, 1)),
                HttpStatus.CONFLICT, "MSG307");
    }

    @Test
    @DisplayName("UTCID13 A: Order 4 is COMPLETED -> 409 MSG164")
    void utcid13_completedOrderRefused() {
        with(order4, "status", SalesOrderStatus.COMPLETED);

        assertRefusedNothingSaved(manager2, 4L, req(null, null, line(41L, 1)),
                HttpStatus.CONFLICT, "MSG164");
    }

    @Test
    @DisplayName("UTCID14 A: BM 31 of store 3 releases store 2 order -> 403 MSG05, nothing saved")
    void utcid14_otherStoreBmForbidden() {
        assertRefusedNothingSaved(manager3, 4L, req(null, null, line(41L, 1)),
                HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID15 A: Unknown order 99999 -> 404 MSG156, nothing saved")
    void utcid15_unknownOrderNotFound() {
        assertRefusedNothingSaved(manager2, 99999L, req(null, null, line(41L, 1)),
                HttpStatus.NOT_FOUND, "MSG156");
    }

    @Test
    @DisplayName("UTCID16 A: Unknown lineId 999 -> 400 MSG166, nothing saved")
    void utcid16_unknownLineIdRefused() {
        assertRefusedNothingSaved(manager2, 4L, req(null, null, line(999L, 1)),
                HttpStatus.BAD_REQUEST, "MSG166");
    }

    @Test
    @DisplayName("UTCID17 B: nowQty 5 exceeds waiting 4 on line 41 -> 400 MSG305, nothing saved")
    void utcid17_nowQtyExceedsWaitingRefused() {
        assertRefusedNothingSaved(manager2, 4L, req(null, null, line(41L, 5)),
                HttpStatus.BAD_REQUEST, "MSG305");
    }

    @Test
    @DisplayName("UTCID18 B: All lines nowQty 0 -> 400 MSG02, nothing saved")
    void utcid18_allZeroNowQtyRefused() {
        assertRefusedNothingSaved(manager2, 4L, req(null, null, line(41L, 0), line(42L, 0)),
                HttpStatus.BAD_REQUEST, "MSG02");
    }

    @Test
    @DisplayName("UTCID19 A: Sellable P1 is 0 -> 409 MSG171, nothing saved")
    void utcid19_zeroSellableRefused() {
        sellable.put(P1, 0);

        assertRefusedNothingSaved(manager2, 4L, req(null, null, line(41L, 4)),
                HttpStatus.CONFLICT, "MSG171");
    }

    @Test
    @DisplayName("UTCID20 B: P1 sellable 2 of 4, P2 sellable 2 of 2 -> new order P1 x2 + P2 x2, order 4 keeps P1 x2, P2 deleted")
    void utcid20_partialStockCapsReleasedQtyAndDeletesFulfilledLine() {
        sellable.put(P1, 2);

        SalesOrderDetail detail = service.release(manager2, 4L, req(null, null, line(41L, 4), line(42L, 2)));

        assertThat(detail.id()).isNotEqualTo(4L);
        assertThat(detail.lines()).extracting(SalesOrderDetail.Line::productId, SalesOrderDetail.Line::requestedQty)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(P1, 2),
                        org.assertj.core.groups.Tuple.tuple(P2, 2));
        assertThat(linesOf(4L)).singleElement().satisfies(l -> {
            assertThat(l.getProductId()).isEqualTo(P1);
            assertThat(l.getRequestedQty()).isEqualTo(2);
        });
    }

    @Test
    @DisplayName("UTCID21 A: P2 has no retail price in effect when releasing P2 -> 400 MSG160")
    void utcid21_releasedLineMissingRetailPriceRefused() {
        retailPrices.remove(P2);

        assertRefusedNothingSaved(manager2, 4L, req(null, null, line(42L, 2)),
                HttpStatus.BAD_REQUEST, "MSG160");
    }
}
