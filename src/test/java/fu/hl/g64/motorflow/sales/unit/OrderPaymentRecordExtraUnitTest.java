package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.operation.dto.AttachmentUpload;
import fu.hl.g64.motorflow.operation.entity.enums.OwnerType;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.sales.dto.OrderPaymentRequest;
import fu.hl.g64.motorflow.sales.dto.SettlementResult;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionCallback;

import java.util.List;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.auth;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Legacy SalesOrderSettlementServiceImpl.recordPayment cases outside the Report 5.1 sheet, preserved for regression
 * coverage.
 */
class OrderPaymentRecordExtraUnitTest extends SettlementUnitTestBase {

    private static OrderPaymentRequest cash(long amount, Long tendered, long expectedPayable) {
        return new OrderPaymentRequest(amount, tendered, PaymentMethod.CASH, null, true, expectedPayable, List.of());
    }

    private SettlementResult record(AuthenticatedUser seller, OrderPaymentRequest request) {
        SettlementResult result = service.recordPayment(seller, 10, request);
        assertThat(result.paymentId()).isEqualTo(700);
        return result;
    }

    private void assertRefused(AuthenticatedUser seller, long orderId, OrderPaymentRequest request, HttpStatus status,
                               String code) {
        assertBusiness(() -> service.recordPayment(seller, orderId, request), status, code);
        verify(payments, never()).saveAndFlush(any());
        verify(inventory, never()).takeOutAll(anyList());
    }

    @Test
    @DisplayName("Extra B: tendered equals amount 250,000 -> COMPLETED")
    void tenderedEqualsAmountCompletesOrder() {
        SettlementResult result = record(manager, cash(250_000, 250_000L, 250_000));

        assertThat(result.completed()).isTrue();
        assertThat(order.getStatus()).isEqualTo(SalesOrderStatus.COMPLETED);
    }

    @Test
    @DisplayName("Extra B: 1 dong payment -> kept, still CONFIRMED")
    void oneDongPaymentKeepsConfirmed() {
        SettlementResult result = record(manager, cash(1, null, 250_000));

        assertThat(result.completed()).isFalse();
        assertThat(order.getStatus()).isEqualTo(SalesOrderStatus.CONFIRMED);
    }

    @Test
    @DisplayName("Extra N: 100,000 cash with receipt photo -> attached to payment 700")
    void receiptPhotoAttachedToPayment() {
        List<AttachmentUpload> photo = List.of(new AttachmentUpload("pay/bien-lai.jpg", "bien-lai.jpg",
                "image/jpeg", 1000L));

        SettlementResult result = record(manager, new OrderPaymentRequest(100_000L, null, PaymentMethod.CASH, null,
                true, 250_000L, photo));

        assertThat(result.completed()).isFalse();
        verify(attachments).attach(OwnerType.PAYMENT, 700L, photo, 5L);
    }

    @Test
    @DisplayName("Extra B: order cancelled right after payment -> payment kept, not completed")
    void orderCancelledBeforeSecondTxDoesNotComplete() {
        int[] calls = {0};
        doAnswer(inv -> {
            if (calls[0]++ == 1) {
                status(SalesOrderStatus.CANCELLED);
            }
            return inv.<TransactionCallback<?>>getArgument(0).doInTransaction(null);
        }).when(transactions).execute(any());

        SettlementResult result = record(manager, cash(250_000, null, 250_000));

        assertThat(result.completed()).isFalse();
        assertThat(result.completionBlockedCode()).isNull();
        assertThat(paid).hasSize(1);
    }

    @Test
    @DisplayName("Extra A: order 10 is still a draft -> MSG156")
    void draftOrderThrowsMsg156() {
        draft();

        assertRefused(manager, 10, cash(1, null, 250_000), HttpStatus.NOT_FOUND, "MSG156");
    }

    @Test
    @DisplayName("Extra A: Staff 7 of store 2 is not a seller -> MSG05")
    void staffCannotRecordPaymentThrowsMsg05() {
        assertRefused(auth(7, Role.STAFF, 2L), 10, cash(1, null, 250_000), HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("Extra B: null evidence list -> saved, nothing attached")
    void nullEvidenceListSkipsAttach() {
        SettlementResult result = record(manager, new OrderPaymentRequest(100_000L, null, PaymentMethod.CASH, null,
                true, 250_000L, null));

        assertThat(result.completed()).isFalse();
        verify(attachments, never()).attach(any(), anyLong(), any(), anyLong());
    }
}
