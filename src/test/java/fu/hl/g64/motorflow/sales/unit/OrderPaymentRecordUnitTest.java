package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.receivable.entity.Payment;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentStatus;
import fu.hl.g64.motorflow.sales.dto.OrderPaymentRequest;
import fu.hl.g64.motorflow.sales.dto.SettlementResult;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.enums.CompletionType;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.sales.helper.SalesOrderHistory;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;

import java.util.List;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Report 5.1, sheet OrderPayment.recordPayment: SalesOrderSettlementServiceImpl.recordPayment(seller, orderId,
 * request), UTCID01-17.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class OrderPaymentRecordUnitTest extends SettlementSheetUnitTestBase {

    private SalesOrder order1;

    @BeforeEach
    void orderData() {
        order1 = confirmedOrder(1L, C2);
    }

    private static OrderPaymentRequest cash(long amount, Long tendered, long expectedPayable) {
        return new OrderPaymentRequest(amount, tendered, PaymentMethod.CASH, null, true, expectedPayable, List.of());
    }

    private static OrderPaymentRequest transfer(long amount, Long tendered, String reference, boolean verified,
                                              long expectedPayable) {
        return new OrderPaymentRequest(amount, tendered, PaymentMethod.BANK_TRANSFER, reference, verified,
                expectedPayable, List.of());
    }

    private void assertRefused(AuthenticatedUser seller, long orderId, OrderPaymentRequest request, HttpStatus status,
                               String code) {
        assertBusiness(() -> service.recordPayment(seller, orderId, request), status, code);
        verify(payments, never()).saveAndFlush(any());
        verify(inventory, never()).takeOutAll(anyList());
    }

    @Test
    @DisplayName("UTCID01 N: 500,000 cash, 600,000 tendered -> COMPLETED (PAID), stock out & audit")
    void utcid01_fullCashPaymentCompletesOrder() {
        SettlementResult result = service.recordPayment(manager2, 1L, cash(500_000L, 600_000L, 500_000L));

        assertThat(result.completed()).isTrue();
        assertThat(order1.getStatus()).isEqualTo(SalesOrderStatus.COMPLETED);
        assertThat(order1.getCompletionType()).isEqualTo(CompletionType.PAID);
        assertThat(paid).singleElement().satisfies(p -> {
            assertThat(p.getAmount()).isEqualTo(500_000L);
            assertThat(p.getTenderedAmount()).isEqualTo(600_000L);
        });
        verify(inventory).takeOutAll(argThat(list -> list.size() == 2
                && list.stream().allMatch(o -> o.movementType() == MovementType.SALE_ISSUE)));
        assertThat(history).anyMatch(step -> SalesOrderHistory.COMPLETED.equals(step.getAction()));
    }

    @Test
    @DisplayName("UTCID02 N: Partial 200,000 cash -> completed=false, still CONFIRMED, no stock out")
    void utcid02_partialCashKeepsOrderConfirmed() {
        SettlementResult result = service.recordPayment(manager2, 1L, cash(200_000L, 200_000L, 500_000L));

        assertThat(result.completed()).isFalse();
        assertThat(order1.getStatus()).isEqualTo(SalesOrderStatus.CONFIRMED);
        assertThat(paid).singleElement().satisfies(p -> assertThat(p.getAmount()).isEqualTo(200_000L));
        assertThat(collections.of(order1).payable(500_000L)).isEqualTo(300_000L);
        verify(inventory, never()).takeOutAll(anyList());
    }

    @Test
    @DisplayName("UTCID03 N: Unverified bank transfer FT002 500,000 -> completed=false, payment UNVERIFIED")
    void utcid03_unverifiedBankTransferDoesNotComplete() {
        SettlementResult result = service.recordPayment(manager2, 1L,
                transfer(500_000L, null, "FT002", false, 500_000L));

        assertThat(result.completed()).isFalse();
        assertThat(order1.getStatus()).isEqualTo(SalesOrderStatus.CONFIRMED);
        assertThat(paid).singleElement().satisfies(p -> {
            assertThat(p.getStatus()).isEqualTo(PaymentStatus.UNVERIFIED);
            assertThat(p.getTransactionReference()).isEqualTo("FT002");
        });
    }

    @Test
    @DisplayName("UTCID04 B: Amount 500,001 > payable 500,000 -> 400 MSG181, no payment saved")
    void utcid04_amountExceedsPayableRefused() {
        assertRefused(manager2, 1L, cash(500_001L, 500_001L, 500_000L), HttpStatus.BAD_REQUEST, "MSG181");
    }

    @Test
    @DisplayName("UTCID05 A: Stale expectedPayable 400,000 != 500,000 -> 409 MSG194, no payment saved")
    void utcid05_staleExpectedPayableRefused() {
        assertRefused(manager2, 1L, cash(500_000L, 500_000L, 400_000L), HttpStatus.CONFLICT, "MSG194");
    }

    @Test
    @DisplayName("UTCID06 A: Already paid 500,000 -> 409 MSG180")
    void utcid06_nothingPayableRefused() {
        collected(1L, 1L, 500_000L, true);

        assertRefused(manager2, 1L, cash(1_000L, 1_000L, 0L), HttpStatus.CONFLICT, "MSG180");
    }

    @Test
    @DisplayName("UTCID07 A: Cash tendered 400,000 < amount 500,000 -> 400 MSG182")
    void utcid07_tenderedBelowAmountRefused() {
        assertRefused(manager2, 1L, cash(500_000L, 400_000L, 500_000L), HttpStatus.BAD_REQUEST, "MSG182");
    }

    @Test
    @DisplayName("UTCID08 A: Bank transfer FT002 with tenderedAmount 500,000 -> 400 MSG182")
    void utcid08_bankTransferWithTenderedRefused() {
        assertRefused(manager2, 1L, transfer(500_000L, 500_000L, "FT002", true, 500_000L),
                HttpStatus.BAD_REQUEST, "MSG182");
    }

    @Test
    @DisplayName("UTCID09 N: A verified transfer without a reference can settle the order")
    void utcid09_bankTransferWithoutReference() {
        SettlementResult result = service.recordPayment(manager2, 1L,
                transfer(500_000L, null, null, true, 500_000L));
        assertThat(result.completed()).isTrue();
        assertThat(paid).singleElement().satisfies(p -> {
            assertThat(p.getPaymentMethod()).isEqualTo(PaymentMethod.BANK_TRANSFER);
            assertThat(p.getTransactionReference()).isNull();
        });
    }

    @Test
    @DisplayName("UTCID10 A: Duplicate transactionReference FT001 already used by payment 2 -> 409 MSG151")
    void utcid10_duplicateReferenceRefused() {
        paid.add(withId(Payment.verifiedDebtPayment(100_000L, null, PaymentMethod.BANK_TRANSFER, "FT001", 21L,
                NOW.minusDays(1)), 2L));

        assertRefused(manager2, 1L, transfer(500_000L, null, "FT001", true, 500_000L),
                HttpStatus.CONFLICT, "MSG151");
    }

    @Test
    @DisplayName("UTCID11 A: Order 1 is PICKED -> 409 MSG179")
    void utcid11_pickedOrderRefused() {
        status(order1, SalesOrderStatus.PICKED);

        assertRefused(manager2, 1L, cash(500_000L, 500_000L, 500_000L), HttpStatus.CONFLICT, "MSG179");
    }

    @Test
    @DisplayName("UTCID12 A: Order 1 is AWAITING_STOCK -> 409 MSG308")
    void utcid12_waitingOrderRefused() {
        status(order1, SalesOrderStatus.AWAITING_STOCK);

        assertRefused(manager2, 1L, cash(500_000L, 500_000L, 500_000L), HttpStatus.CONFLICT, "MSG308");
    }

    @Test
    @DisplayName("UTCID13 A: Order 1 is COMPLETED -> 409 MSG164")
    void utcid13_completedOrderRefused() {
        status(order1, SalesOrderStatus.COMPLETED);

        assertRefused(manager2, 1L, cash(500_000L, 500_000L, 500_000L), HttpStatus.CONFLICT, "MSG164");
    }

    @Test
    @DisplayName("UTCID14 A: BM 31 of store 3 records payment for store 2 order -> 403 MSG05")
    void utcid14_otherStoreBmForbidden() {
        assertRefused(manager3, 1L, cash(500_000L, 500_000L, 500_000L), HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID15 A: Unknown order 99999 -> 404 MSG156")
    void utcid15_unknownOrderNotFound() {
        assertRefused(manager2, 99999L, cash(500_000L, 500_000L, 500_000L), HttpStatus.NOT_FOUND, "MSG156");
    }

    @Test
    @DisplayName("UTCID16 A: Sellable P1 is 3 < 4 -> completed=false, MSG171 returned, payment kept, no stock out")
    void utcid16_insufficientStockReturnsBlockedCodeAndKeepsPayment() {
        sellable.put(P1, 3);

        SettlementResult result = service.recordPayment(manager2, 1L, cash(500_000L, 500_000L, 500_000L));

        assertThat(result.completed()).isFalse();
        assertThat(result.completionBlockedCode()).isEqualTo("MSG171");
        assertThat(paid).hasSize(1);
        verify(inventory, never()).takeOutAll(anyList());
    }

    @Test
    @DisplayName("UTCID17 A: Lock timeout during completion -> completed=false, MSG195 returned, payment kept")
    void utcid17_lockTimeoutReturnsMsg195AndKeepsPayment() {
        when(inventory.takeOutAll(anyList())).thenThrow(new PessimisticLockingFailureException("lock timeout"));

        SettlementResult result = service.recordPayment(manager2, 1L, cash(500_000L, 500_000L, 500_000L));

        assertThat(result.completed()).isFalse();
        assertThat(result.completionBlockedCode()).isEqualTo("MSG195");
        assertThat(paid).hasSize(1);
        assertThat(order1.getStatus()).isEqualTo(SalesOrderStatus.CONFIRMED);
    }
}
