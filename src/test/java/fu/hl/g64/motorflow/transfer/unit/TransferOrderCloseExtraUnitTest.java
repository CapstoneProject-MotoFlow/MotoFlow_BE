package fu.hl.g64.motorflow.transfer.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.inventory.dto.MovePosting;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.sales.helper.PickingGuide;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.transfer.dto.TransferOrderDetailResponse;
import fu.hl.g64.motorflow.transfer.entity.TransferOrder;
import fu.hl.g64.motorflow.transfer.entity.TransferOrderLine;
import fu.hl.g64.motorflow.transfer.entity.enums.TransferOrderStatus;
import fu.hl.g64.motorflow.transfer.helper.TransferReconciliation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.with;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Legacy TransferOrder.close test cases retained outside Report 5.1 sheet mapping. */
class TransferOrderCloseExtraUnitTest extends TransferOrderUnitTestBase {

    private final AuthenticatedUser owner = auth(1, Role.OWNER, null);

    private TransferOrder order;
    private TransferOrderLine lineP1;
    private int sourceSellable;

    @BeforeEach
    void defaultData() {
        order = withId(TransferOrder.create(null, 1L, 2L, 1L, NOW), 1);
        order.dispatch(11L, null, null, NOW);
        with(order, "status", TransferOrderStatus.RECONCILING);
        lineP1 = TransferOrderLine.create(1L, P1, 5, null);
        lineP1.recordPrepared(5);
        lineP1.recordDispatched(5);
        figures.put(P1, new TransferReconciliation.Part(5, 5, 0, 0, 0, 0, 0, 0, 0, 0,
                TransferReconciliation.Rules.NONE));
        sourceSellable = 10;
        when(orders.findByIdForUpdate(anyLong())).thenReturn(Optional.empty());
        when(orders.findByIdForUpdate(1L)).thenAnswer(inv -> Optional.of(order));
        when(lines.findByTransferOrderIdOrderByProductId(1L)).thenAnswer(inv -> List.of(lineP1));
        when(lines.openReceiptQty(1L)).thenReturn(List.of());
        when(guide.parts(eq(1L), any(), any())).thenAnswer(inv -> Map.of(P1,
                new PickingGuide.Part(sourceSellable, 0, null, null, List.of(), List.of())));
    }

    private void excess(int received, int confirmed, int sellable) {
        figures.put(P1, new TransferReconciliation.Part(5, received, received - 5, 0, 0, 0, 0, received - 5, 0, 0,
                TransferReconciliation.Rules.NONE));
        lineP1.confirmExtraDispatch(confirmed);
        sourceSellable = sellable;
    }

    @SuppressWarnings("unchecked")
    private List<MovePosting> postedMoves() {
        ArgumentCaptor<List<MovePosting>> moves = ArgumentCaptor.forClass(List.class);
        verify(posting).moveAll(moves.capture());
        return moves.getValue();
    }

    private void assertClosed(TransferOrderDetailResponse result) {
        assertThat(result.status()).isEqualTo(TransferOrderStatus.CLOSED);
        verify(warehouseTasks).cancelForDocument(TaskType.TRANSFER_RECEIVING, 1L);
        verify(notifications).notifyStoreManagers(eq(1L), eq("TRANSFER_CLOSED"), anyString(), anyString(), eq(1L));
        verify(notifications).notifyStoreManagers(eq(2L), eq("TRANSFER_CLOSED"), anyString(), anyString(), eq(1L));
    }

    private void assertNotClosed() {
        assertThat(order.getStatus()).isNotEqualTo(TransferOrderStatus.CLOSED);
        verify(posting, never()).moveAll(any());
        verify(auditLog, never()).save(any());
    }

    private void assertExtraDispatch(int quantity) {
        assertThat(postedMoves()).singleElement().satisfies(move -> {
            assertThat(move.productId()).isEqualTo(P1);
            assertThat(move.quantity()).isEqualTo(quantity);
            assertThat(move.movementType()).isEqualTo(MovementType.TRANSFER_EXTRA_DISPATCH);
            assertThat(move.fromStoreId()).isEqualTo(1L);
            assertThat(move.fromStatus()).isEqualTo(StockStatus.AVAILABLE);
            assertThat(move.toStoreId()).isEqualTo(2L);
        });
    }

    @Test
    @DisplayName("Extra N: legacy excess 1 confirmed, source has 3 -> extra dispatch P1 x1")
    void legacyExcessOneConfirmedDispatched() {
        excess(6, 1, 3);

        assertClosed(service.close(owner, 1));
        assertExtraDispatch(1);
    }

    @Test
    @DisplayName("Extra B: legacy excess 2 confirmed, source has exactly 2 -> extra dispatch P1 x2")
    void legacyExcessTwoConfirmedExactSellableDispatched() {
        excess(7, 2, 2);

        assertClosed(service.close(owner, 1));
        assertExtraDispatch(2);
    }

    @Test
    @DisplayName("Extra B: legacy excess 2 confirmed, source has 1 -> MSG223")
    void legacyExcessTwoConfirmedShortAtSourceRefused() {
        excess(7, 2, 1);

        assertBusiness(() -> service.close(owner, 1), HttpStatus.CONFLICT, "MSG223");
        assertNotClosed();
    }

    @Test
    @DisplayName("Extra N: order already CLOSED -> returned unchanged")
    void alreadyClosedReturnedUnchanged() {
        order.close(1L, NOW);

        TransferOrderDetailResponse result = service.close(owner, 1);

        assertThat(result.status()).isEqualTo(TransferOrderStatus.CLOSED);
        verify(posting, never()).moveAll(any());
        verify(auditLog, never()).save(any());
    }

    @Test
    @DisplayName("Extra A: legacy excess 1 not confirmed by the source -> MSG222")
    void legacyExcessUnconfirmedRefused() {
        excess(6, 0, 10);

        assertBusiness(() -> service.close(owner, 1), HttpStatus.CONFLICT, "MSG222");
        assertNotClosed();
    }
}
