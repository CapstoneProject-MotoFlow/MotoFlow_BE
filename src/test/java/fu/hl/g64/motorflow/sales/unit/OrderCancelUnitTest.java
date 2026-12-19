package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.operation.entity.WarehouseTask;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.receivable.entity.Payment;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentStatus;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentType;
import fu.hl.g64.motorflow.sales.dto.CancelSalesOrderRequest;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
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

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.TODAY;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Report 5.1, sheet OrderPayment.cancel: SalesOrderSettlementServiceImpl.cancel(seller, orderId, request), UTCID01-13.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class OrderCancelUnitTest extends SettlementSheetUnitTestBase {

    private static final String REASON = "Khách đổi ý";
    private static final CancelSalesOrderRequest NO_REFUND = new CancelSalesOrderRequest(REASON, null);

    private SalesOrder order3;

    @BeforeEach
    void order3Data() {
        order3 = withId(SalesOrder.create(2L, new SalesOrder.Customer(C2, "C2", "0901000002", "Ha Noi"),
                PriceType.WHOLESALE, BigDecimal.ZERO.setScale(2), null, 21L, NOW.minusHours(1)), 3L);
        saved.put(3L, order3);
    }

    private static CancelSalesOrderRequest refund(long amount, PaymentMethod method, String ref) {
        return new CancelSalesOrderRequest(REASON, new CancelSalesOrderRequest.Refund(amount, method, ref, true));
    }

    private void assertRefused(AuthenticatedUser seller, long orderId, CancelSalesOrderRequest request,
                               HttpStatus status, String code) {
        assertBusiness(() -> service.cancel(seller, orderId, request), status, code);
        verify(warehouseTasks, never()).cancelForDocument(any(), anyLong());
        verify(auditLog, never()).save(any());
        if (saved.containsKey(orderId)) {
            assertThat(saved.get(orderId).getStatus()).isNotEqualTo(SalesOrderStatus.CANCELLED);
        }
    }

    @Test
    @DisplayName("UTCID01 N: Cancel AWAITING_PICKING with picker 22 -> CANCELLED, task cancelled, 22 notified")
    void utcid01_cancelAwaitingPickingNotifiesPicker() {
        openPickings.add(withId(WarehouseTask.assign(TaskType.PICKING, 3L, 2L, 22L, 21L, NOW.minusMinutes(30)), 60L));

        service.cancel(manager2, 3L, NO_REFUND);

        verify(salesOrders).get(manager2, 3L);
        assertThat(order3.getStatus()).isEqualTo(SalesOrderStatus.CANCELLED);
        verify(warehouseTasks).cancelForDocument(TaskType.PICKING, 3L);
        verify(notifications).notify(eq(22L), eq("SALES_ORDER_CANCELLED"), anyString(), anyString(), eq(3L));
        assertThat(history).anySatisfy(step -> {
            assertThat(step.getAction()).isEqualTo(SalesOrderHistory.CANCELLED);
            assertThat(step.getNewData()).containsEntry("refunded", 0L);
        });
    }

    @Test
    @DisplayName("UTCID02 N: Cancel CONFIRMED with 200,000 paid and 200,000 CASH refund -> CANCELLED, refund saved")
    void utcid02_cancelConfirmedWithFullCashRefund() {
        saved.clear();
        order3 = confirmedOrder(3L, C2);
        collected(1L, 3L, 200_000L, true);

        service.cancel(manager2, 3L, refund(200_000L, PaymentMethod.CASH, null));

        assertThat(order3.getStatus()).isEqualTo(SalesOrderStatus.CANCELLED);
        Payment savedRefund = paid.getLast();
        assertThat(savedRefund.getPaymentType()).isEqualTo(PaymentType.REFUND);
        assertThat(savedRefund.getAmount()).isEqualTo(200_000L);
        assertThat(savedRefund.getStatus()).isEqualTo(PaymentStatus.VERIFIED);
        assertThat(history).anySatisfy(step -> {
            assertThat(step.getAction()).isEqualTo(SalesOrderHistory.CANCELLED);
            assertThat(step.getNewData().get("refund_id")).isEqualTo(savedRefund.getId());
        });
    }

    @Test
    @DisplayName("UTCID03 B: Refund 200,001 > 200,000 held -> 400 MSG183")
    void utcid03_refundExceedsHeldRefused() {
        saved.clear();
        order3 = confirmedOrder(3L, C2);
        collected(1L, 3L, 200_000L, true);

        assertRefused(manager2, 3L, refund(200_001L, PaymentMethod.CASH, null),
                HttpStatus.BAD_REQUEST, "MSG183");
    }

    @Test
    @DisplayName("UTCID04 A: Partial refund 100,000 leaves 100,000 held -> 409 MSG185, order not cancelled")
    void utcid04_partialRefundLeavesMoneyHeldRefused() {
        saved.clear();
        order3 = confirmedOrder(3L, C2);
        collected(1L, 3L, 200_000L, true);

        assertRefused(manager2, 3L, refund(100_000L, PaymentMethod.CASH, null),
                HttpStatus.CONFLICT, "MSG185");
    }

    @Test
    @DisplayName("UTCID05 A: 200,000 held with null refund -> 409 MSG185")
    void utcid05_nullRefundWhileMoneyHeldRefused() {
        saved.clear();
        order3 = confirmedOrder(3L, C2);
        collected(1L, 3L, 200_000L, true);

        assertRefused(manager2, 3L, NO_REFUND, HttpStatus.CONFLICT, "MSG185");
    }

    @Test
    @DisplayName("UTCID06 A: 200,000 unverified payment blocks cancellation -> 409 MSG184")
    void utcid06_unverifiedPaymentBlocksCancel() {
        saved.clear();
        order3 = confirmedOrder(3L, C2);
        collected(1L, 3L, 200_000L, false);

        assertRefused(manager2, 3L, NO_REFUND, HttpStatus.CONFLICT, "MSG184");
    }

    @Test
    @DisplayName("UTCID07 N: BANK_TRANSFER refund without a reference -> CANCELLED, refund saved")
    void utcid07_bankTransferRefundWithoutReferenceIsSaved() {
        saved.clear();
        order3 = confirmedOrder(3L, C2);
        collected(1L, 3L, 200_000L, true);

        service.cancel(manager2, 3L, refund(200_000L, PaymentMethod.BANK_TRANSFER, null));

        assertThat(order3.getStatus()).isEqualTo(SalesOrderStatus.CANCELLED);
        Payment savedRefund = paid.getLast();
        assertThat(savedRefund.getPaymentType()).isEqualTo(PaymentType.REFUND);
        assertThat(savedRefund.getPaymentMethod()).isEqualTo(PaymentMethod.BANK_TRANSFER);
        assertThat(savedRefund.getTransactionReference()).isNull();
        assertThat(savedRefund.getStatus()).isEqualTo(PaymentStatus.VERIFIED);
    }

    @Test
    @DisplayName("UTCID08 N: Cancel AWAITING_STOCK with 300,000 valid deposit and full refund -> DEPOSIT_REFUND 300,000")
    void utcid08_cancelWaitingOrderWithFullDepositRefund() {
        saved.clear();
        order3 = waitingOrder(3L, 300_000L, TODAY.plusDays(3));

        service.cancel(manager2, 3L, refund(300_000L, PaymentMethod.BANK_TRANSFER, "   "));

        assertThat(order3.getStatus()).isEqualTo(SalesOrderStatus.CANCELLED);
        assertThat(order3.getDepositForfeitedAmount()).isNull();
        Payment savedRefund = paid.getLast();
        assertThat(savedRefund.getPaymentType()).isEqualTo(PaymentType.DEPOSIT_REFUND);
        assertThat(savedRefund.getPaymentMethod()).isEqualTo(PaymentMethod.BANK_TRANSFER);
        assertThat(savedRefund.getTransactionReference()).isNull();
        assertThat(savedRefund.getAmount()).isEqualTo(300_000L);
    }

    @Test
    @DisplayName("UTCID09 A: Cancel AWAITING_STOCK with 300,000 deposit and refund 200,000 -> 400 MSG331")
    void utcid09_cancelWaitingOrderPartialDepositRefundRefused() {
        saved.clear();
        order3 = waitingOrder(3L, 300_000L, TODAY.plusDays(3));

        assertRefused(manager2, 3L, refund(200_000L, PaymentMethod.CASH, null),
                HttpStatus.BAD_REQUEST, "MSG331");
    }

    @Test
    @DisplayName("UTCID10 N: Owner cancels AWAITING_STOCK with 300,000 deposit and null refund -> deposit forfeited")
    void utcid10_ownerCancelsWaitingOrderForfeitsDeposit() {
        saved.clear();
        order3 = waitingOrder(3L, 300_000L, TODAY.plusDays(3));

        service.cancel(owner, 3L, NO_REFUND);

        assertThat(order3.getStatus()).isEqualTo(SalesOrderStatus.CANCELLED);
        assertThat(order3.getDepositForfeitedAmount()).isEqualTo(300_000L);
        assertThat(history).anySatisfy(step -> {
            assertThat(step.getAction()).isEqualTo(SalesOrderHistory.CANCELLED);
            assertThat(step.getNewData()).containsEntry("deposit_forfeited", 300_000L);
        });
    }

    @Test
    @DisplayName("UTCID11 A: Cancel COMPLETED order -> 409 MSG164")
    void utcid11_completedOrderRefused() {
        status(order3, SalesOrderStatus.COMPLETED);

        assertRefused(manager2, 3L, NO_REFUND, HttpStatus.CONFLICT, "MSG164");
    }

    @Test
    @DisplayName("UTCID12 A: BM 31 of store 3 cancels store 2 order -> 403 MSG05")
    void utcid12_otherStoreBmForbidden() {
        assertRefused(manager3, 3L, NO_REFUND, HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID13 A: Unknown order 99999 -> 404 MSG156")
    void utcid13_unknownOrderNotFound() {
        assertRefused(manager2, 99999L, NO_REFUND, HttpStatus.NOT_FOUND, "MSG156");
    }
}
