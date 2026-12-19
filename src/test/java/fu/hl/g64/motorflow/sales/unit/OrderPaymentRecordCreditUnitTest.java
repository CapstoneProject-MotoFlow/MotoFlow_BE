package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentStatus;
import fu.hl.g64.motorflow.sales.dto.OrderCreditRequest;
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
import org.springframework.http.HttpStatus;

import java.time.LocalDate;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Report 5.1, sheet OrderPayment.recordCredit: SalesOrderSettlementServiceImpl.recordCredit(seller, orderId,
 * request), UTCID01-18.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class OrderPaymentRecordCreditUnitTest extends SettlementSheetUnitTestBase {

    private static final LocalDate DUE = LocalDate.of(2026, 12, 27);

    private SalesOrder order2;

    @BeforeEach
    void creditOrderData() {
        order2 = confirmedOrder(2L, C2);
    }

    private static OrderCreditRequest creditReq(long creditAmount, LocalDate dueDate, Long cashAmount,
                                                Long tenderedAmount, Long transferAmount, String reference) {
        return new OrderCreditRequest(1, creditAmount, dueDate, true, cashAmount, tenderedAmount, transferAmount,
                reference);
    }

    private void assertRefused(AuthenticatedUser seller, OrderCreditRequest request, HttpStatus status, String code) {
        assertBusiness(() -> service.recordCredit(seller, 2L, request), status, code);
        verify(receivables, never()).save(any());
        verify(inventory, never()).takeOutAll(anyList());
    }

    @Test
    @DisplayName("UTCID01 N: Full credit 500,000 due 2026-12-27 -> COMPLETED (CREDIT), receivable & stock out")
    void utcid01_fullCreditCompletesOrder() {
        service.recordCredit(manager2, 2L, creditReq(500_000L, DUE, null, null, null, null));

        verify(salesOrders).get(manager2, 2L);
        assertThat(order2.getStatus()).isEqualTo(SalesOrderStatus.COMPLETED);
        assertThat(order2.getCompletionType()).isEqualTo(CompletionType.CREDIT);
        assertThat(createdReceivables).singleElement().satisfies(r -> {
            assertThat(r.getCustomerId()).isEqualTo(C2);
            assertThat(r.getStoreId()).isEqualTo(2L);
            assertThat(r.getOriginalAmount()).isEqualTo(500_000L);
            assertThat(r.getDueDate()).isEqualTo(DUE);
        });
        verify(inventory).takeOutAll(anyList());
        assertThat(history).anySatisfy(step -> {
            assertThat(step.getAction()).isEqualTo(SalesOrderHistory.COMPLETED);
            assertThat(step.getNewData()).containsEntry("credit_amount", 500_000L);
        });
    }

    @Test
    @DisplayName("UTCID02 N: Cash prepayment 200,000 + credit 300,000 -> verified cash saved, receivable 300,000")
    void utcid02_cashPrepaymentAndCredit() {
        service.recordCredit(manager2, 2L, creditReq(300_000L, DUE, 200_000L, 200_000L, null, null));

        assertThat(order2.getStatus()).isEqualTo(SalesOrderStatus.COMPLETED);
        assertThat(order2.getCompletionType()).isEqualTo(CompletionType.CREDIT);
        assertThat(paid).singleElement().satisfies(p -> {
            assertThat(p.getPaymentMethod()).isEqualTo(PaymentMethod.CASH);
            assertThat(p.getAmount()).isEqualTo(200_000L);
            assertThat(p.getStatus()).isEqualTo(PaymentStatus.VERIFIED);
        });
        assertThat(createdReceivables).singleElement().satisfies(r ->
                assertThat(r.getOriginalAmount()).isEqualTo(300_000L));
    }

    @Test
    @DisplayName("UTCID03 N: Bank transfer prepayment 100,000 FT002 + credit 400,000 -> verified transfer, receivable 400,000")
    void utcid03_transferPrepaymentAndCredit() {
        service.recordCredit(manager2, 2L, creditReq(400_000L, DUE, null, null, 100_000L, "FT002"));

        assertThat(order2.getStatus()).isEqualTo(SalesOrderStatus.COMPLETED);
        assertThat(order2.getCompletionType()).isEqualTo(CompletionType.CREDIT);
        assertThat(paid).singleElement().satisfies(p -> {
            assertThat(p.getPaymentMethod()).isEqualTo(PaymentMethod.BANK_TRANSFER);
            assertThat(p.getAmount()).isEqualTo(100_000L);
            assertThat(p.getTransactionReference()).isEqualTo("FT002");
            assertThat(p.getStatus()).isEqualTo(PaymentStatus.VERIFIED);
        });
        assertThat(createdReceivables).singleElement().satisfies(r ->
                assertThat(r.getOriginalAmount()).isEqualTo(400_000L));
    }

    @Test
    @DisplayName("UTCID04 B: Due date one week from today 2026-12-04, the earliest allowed -> COMPLETED (CREDIT)")
    void utcid04_dueDateOneWeekAheadAccepted() {
        LocalDate earliest = LocalDate.of(2026, 12, 4);

        service.recordCredit(manager2, 2L, creditReq(500_000L, earliest, null, null, null, null));

        assertThat(order2.getStatus()).isEqualTo(SalesOrderStatus.COMPLETED);
        assertThat(createdReceivables).singleElement().satisfies(r -> {
            assertThat(r.getOriginalAmount()).isEqualTo(500_000L);
            assertThat(r.getDueDate()).isEqualTo(earliest);
        });
    }

    @Test
    @DisplayName("UTCID05 B: Due date 2026-12-03, six days ahead -> 400 MSG178, no receivable created")
    void utcid05_dueDateWithinAWeekRefused() {
        assertRefused(manager2, creditReq(500_000L, LocalDate.of(2026, 12, 3), null, null, null, null),
                HttpStatus.BAD_REQUEST, "MSG178");
    }

    @Test
    @DisplayName("UTCID06 A: Walk-in customer -> 400 MSG188")
    void utcid06_walkInCustomerRefused() {
        saved.clear();
        lines.clear();
        history.clear();
        order2 = confirmedOrder(2L, null);

        assertRefused(manager2, creditReq(500_000L, DUE, null, null, null, null),
                HttpStatus.BAD_REQUEST, "MSG188");
    }

    @Test
    @DisplayName("UTCID07 A: Customer C1 not credit eligible -> 409 MSG189")
    void utcid07_nonEligibleCustomerRefused() {
        saved.clear();
        lines.clear();
        history.clear();
        order2 = confirmedOrder(2L, C1);

        assertRefused(manager2, creditReq(500_000L, DUE, null, null, null, null),
                HttpStatus.CONFLICT, "MSG189");
    }

    @Test
    @DisplayName("UTCID08 A: creditAmount 450,000 != unpaid 500,000 -> 409 MSG190")
    void utcid08_mismatchedCreditAmountRefused() {
        assertRefused(manager2, creditReq(450_000L, DUE, null, null, null, null),
                HttpStatus.CONFLICT, "MSG190");
    }

    @Test
    @DisplayName("UTCID09 B: Cash prepayment 500,000 leaves 0 credit -> 400 MSG347")
    void utcid09_zeroRemainingCreditRefused() {
        assertRefused(manager2, creditReq(1L, DUE, 500_000L, 500_000L, null, null),
                HttpStatus.BAD_REQUEST, "MSG347");
    }

    @Test
    @DisplayName("UTCID10 A: Existing unverified payment 100,000 -> 409 MSG184")
    void utcid10_unverifiedPaymentBlocksCredit() {
        collected(1L, 2L, 100_000L, false);

        assertRefused(manager2, creditReq(400_000L, DUE, null, null, null, null),
                HttpStatus.CONFLICT, "MSG184");
    }

    @Test
    @DisplayName("UTCID11 A: Overpaid 600,000 > 500,000 -> 409 MSG187")
    void utcid11_overpaidBlocksCredit() {
        collected(1L, 2L, 600_000L, true);

        assertRefused(manager2, creditReq(1L, DUE, null, null, null, null),
                HttpStatus.CONFLICT, "MSG187");
    }

    @Test
    @DisplayName("UTCID12 A: Already paid 500,000 in full -> 409 MSG180")
    void utcid12_fullyPaidBlocksCredit() {
        collected(1L, 2L, 500_000L, true);

        assertRefused(manager2, creditReq(1L, DUE, null, null, null, null),
                HttpStatus.CONFLICT, "MSG180");
    }

    @Test
    @DisplayName("UTCID13 A: Cash tendered 100,000 < cash 200,000 -> 400 MSG182")
    void utcid13_tenderedBelowCashRefused() {
        assertRefused(manager2, creditReq(300_000L, DUE, 200_000L, 100_000L, null, null),
                HttpStatus.BAD_REQUEST, "MSG182");
    }

    @Test
    @DisplayName("UTCID14 N: Transfer prepayment without a reference leaves only the balance on credit")
    void utcid14_transferWithoutReference() {
        service.recordCredit(manager2, 2L, creditReq(400_000L, DUE, null, null, 100_000L, null));
        assertThat(paid).singleElement().satisfies(p -> {
            assertThat(p.getPaymentMethod()).isEqualTo(PaymentMethod.BANK_TRANSFER);
            assertThat(p.getTransactionReference()).isNull();
        });
        assertThat(createdReceivables).singleElement().satisfies(r ->
                assertThat(r.getOriginalAmount()).isEqualTo(400_000L));
    }

    @Test
    @DisplayName("UTCID15 A: Order at version 2 while request sends version 1 -> 409 MSG165")
    void utcid15_staleVersionRefused() {
        history.add(fu.hl.g64.motorflow.common.audit.AuditLog.record(SalesOrderHistory.ENTITY, 2L,
                SalesOrderHistory.VERSIONED, 21L, null, null, java.util.Map.of("version", 2),
                fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW.minusMinutes(5)));

        assertRefused(manager2, creditReq(500_000L, DUE, null, null, null, null),
                HttpStatus.CONFLICT, "MSG165");
    }

    @Test
    @DisplayName("UTCID16 A: Order 2 is PICKED, not confirmed -> 409 MSG179")
    void utcid16_pickedOrderRefused() {
        status(order2, SalesOrderStatus.PICKED);

        assertRefused(manager2, creditReq(500_000L, DUE, null, null, null, null),
                HttpStatus.CONFLICT, "MSG179");
    }

    @Test
    @DisplayName("UTCID17 A: BM 31 of store 3 records credit on store 2 order -> 403 MSG05")
    void utcid17_otherStoreBmForbidden() {
        assertRefused(manager3, creditReq(500_000L, DUE, null, null, null, null),
                HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID18 A: Sellable P1 is 3 < 4 -> 409 MSG171, no receivable created, no stock out")
    void utcid18_insufficientStockRefused() {
        sellable.put(P1, 3);

        assertRefused(manager2, creditReq(500_000L, DUE, null, null, null, null),
                HttpStatus.CONFLICT, "MSG171");
    }
}
