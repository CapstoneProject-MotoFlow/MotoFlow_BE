package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.operation.entity.WarehouseTask;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.receivable.entity.Payment;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.sales.dto.CancelSalesOrderRequest;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.enums.PriceType;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.with;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Legacy SalesOrderSettlementServiceImpl.cancel test cases outside the Report 5.1 sheet, preserved for regression
 * coverage.
 */
class OrderCancelExtraUnitTest extends SettlementUnitTestBase {

    private static final String REASON = "  Khách đổi ý  ";
    private static final CancelSalesOrderRequest NO_REFUND = new CancelSalesOrderRequest(REASON, null);

    @BeforeEach
    void data() {
        saved.put(11L, withId(SalesOrder.create(2, new SalesOrder.Customer(null, "Anh Nam", null, null),
                PriceType.RETAIL, BigDecimal.ZERO.setScale(2), null, 5, NOW.minusHours(1)), 11));
        with(this, "nextPayment", 701L);
    }

    private SalesOrder cancel(AuthenticatedUser seller, long orderId, CancelSalesOrderRequest request) {
        service.cancel(seller, orderId, request);
        verify(salesOrders).get(seller, orderId);
        SalesOrder found = saved.get(orderId);
        assertThat(found.getStatus()).isEqualTo(SalesOrderStatus.CANCELLED);
        return found;
    }

    private void assertRefused(AuthenticatedUser seller, long orderId, CancelSalesOrderRequest request,
                               HttpStatus status, String code) {
        assertBusiness(() -> service.cancel(seller, orderId, request), status, code);
        verify(warehouseTasks, never()).cancelForDocument(any(), anyLong());
        verify(auditLog, never()).save(any());
    }

    @Test
    @DisplayName("Extra N: Owner cancels order 11, AWAITING_PICKING with nothing collected")
    void ownerCancelsAwaitingPickingOrder() {
        SalesOrder found = cancel(owner, 11, NO_REFUND);

        assertThat(found.getId()).isEqualTo(11);
    }

    @Test
    @DisplayName("Extra B: order 10 already CANCELLED -> shown again, nothing repeated")
    void alreadyCancelledNoOp() {
        order.cancel(5, "Khách đổi ý", NOW.minusMinutes(5));

        cancel(manager, 10, NO_REFUND);

        verify(warehouseTasks, never()).cancelForDocument(any(), anyLong());
        verify(auditLog, never()).save(any());
    }

    @Test
    @DisplayName("Extra B: Branch Manager holds the picking themself -> CANCELLED, nobody notified")
    void selfHeldPickerNotNotified() {
        openPickings.add(withId(WarehouseTask.assign(TaskType.PICKING, 10, 2, 5, 5, NOW.minusHours(1)), 60));

        cancel(manager, 10, NO_REFUND);

        verify(notifications, never()).notify(anyLong(), anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("Extra A: order 10 is still a draft -> MSG156")
    void draftOrderThrowsMsg156() {
        draft();

        assertRefused(manager, 10, NO_REFUND, HttpStatus.NOT_FOUND, "MSG156");
    }

    @Test
    @DisplayName("Extra A: Staff 7 of store 2 is not a seller -> MSG05")
    void staffCannotCancelThrowsMsg05() {
        assertRefused(auth(7, Role.STAFF, 2L), 10, NO_REFUND, HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("Extra N: 100,000 refunded by bank transfer \" FT2611180009 \" -> CANCELLED")
    void bankTransferRefundTrimsReference() {
        collected(55, 100_000, true);

        cancel(manager, 10, new CancelSalesOrderRequest(REASON,
                new CancelSalesOrderRequest.Refund(100_000L, PaymentMethod.BANK_TRANSFER, " FT2611180009 ", true)));

        assertThat(collections.of(order).verifiedRefunded()).isEqualTo(100_000);
        Payment row = paid.getLast();
        assertThat(row.getId()).isEqualTo(701);
        assertThat(row.getTransactionReference()).isEqualTo("FT2611180009");
    }
}
