package fu.hl.g64.motorflow.transfer.unit;

import fu.hl.g64.motorflow.inventory.dto.MovePosting;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.operation.dto.AttachmentUpload;
import fu.hl.g64.motorflow.operation.entity.WarehouseTask;
import fu.hl.g64.motorflow.operation.entity.enums.OwnerType;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.transfer.dto.TransferDispatchRequest;
import fu.hl.g64.motorflow.transfer.dto.TransferOrderDetailResponse;
import fu.hl.g64.motorflow.transfer.entity.TransferOrder;
import fu.hl.g64.motorflow.transfer.entity.TransferOrderLine;
import fu.hl.g64.motorflow.transfer.entity.enums.TransferOrderStatus;
import fu.hl.g64.motorflow.transfer.helper.TransferReconciliation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Report 5.1, sheet TransferOrder.dispatch: TransferOrderServiceImpl.dispatch(user, id, body), UTCID01-12.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class TransferOrderDispatchUnitTest extends TransferOrderSheetUnitTestBase {

    private static final List<AttachmentUpload> EVIDENCE = List.of(
            new AttachmentUpload("ATT-1", "att1.jpg", "image/jpeg", 1024L));

    private TransferOrder order;
    private WarehouseTask preparation;
    private final List<TransferOrderLine> orderLines = new ArrayList<>();

    @BeforeEach
    void dispatchData() {
        order = withOrder();
        orderLines.clear();
        orderLines.add(preparedLine(P1, 5, 5));
        orderLines.add(preparedLine(P2, 3, 2));
        figures.put(P1, new TransferReconciliation.Part(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, TransferReconciliation.Rules.NONE));
        figures.put(P2, new TransferReconciliation.Part(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, TransferReconciliation.Rules.NONE));

        preparation = WarehouseTask.assign(TaskType.DISPATCH_PREPARATION, 1L, 1L, 12L, 11L, NOW.minusHours(1));
        preparation.submitResult(NOW.minusMinutes(10));

        when(orders.findByIdForUpdate(anyLong())).thenReturn(Optional.empty());
        when(orders.findByIdForUpdate(1L)).thenAnswer(inv -> Optional.of(order));
        when(tasks.findOpenForUpdate(TaskType.DISPATCH_PREPARATION, 1L)).thenAnswer(inv -> Optional.of(preparation));
        when(lines.findByTransferOrderIdOrderByProductId(1L)).thenAnswer(inv -> List.copyOf(orderLines));
    }

    private static TransferOrder withOrder() {
        TransferOrder o = TransferOrder.create(null, 1L, 2L, 1L, NOW.minusHours(2));
        fu.hl.g64.motorflow.support.unit.SheetFixtures.withId(o, 1L);
        return o;
    }

    private static TransferOrderLine preparedLine(long productId, int planned, int prepared) {
        TransferOrderLine line = TransferOrderLine.create(1L, productId, planned, null);
        line.recordPrepared(prepared);
        return line;
    }

    private static TransferDispatchRequest body(String deliverer, String plate, List<AttachmentUpload> evidence,
                                                long... pq) {
        List<TransferDispatchRequest.Line> items = new ArrayList<>();
        for (int i = 0; i < pq.length; i += 2) {
            items.add(new TransferDispatchRequest.Line(pq[i], (int) pq[i + 1]));
        }
        return new TransferDispatchRequest(items, deliverer, plate, evidence);
    }

    private static TransferDispatchRequest body(long... pq) {
        return body(null, null, null, pq);
    }

    @SuppressWarnings("unchecked")
    private List<MovePosting> postedMoves() {
        ArgumentCaptor<List<MovePosting>> moves = ArgumentCaptor.forClass(List.class);
        verify(posting).moveAll(moves.capture());
        return moves.getValue();
    }

    private void assertNothingPosted() {
        verify(posting, never()).moveAll(any());
        verify(auditLog, never()).save(any());
        assertThat(order.getStatus()).isNotEqualTo(TransferOrderStatus.IN_TRANSIT);
    }

    @Test
    @DisplayName("UTCID01 N: bm.kho dispatches P1 x5, P2 x2 with deliverer & ATT-1 -> IN_TRANSIT, audit & notify")
    void utcid01_dispatchesAllPreparedAndAttachesEvidence() {
        TransferOrderDetailResponse result = service.dispatch(bmKho, 1L,
                body("Anh Tuấn", "29C-123.45", EVIDENCE, P1, 5, P2, 2));

        assertThat(result.status()).isEqualTo(TransferOrderStatus.IN_TRANSIT);
        assertThat(postedMoves())
                .extracting(MovePosting::productId, MovePosting::fromStoreId, MovePosting::fromStatus,
                        MovePosting::toStoreId, MovePosting::toStatus, MovePosting::quantity, MovePosting::movementType)
                .containsExactly(
                        tuple(P1, 1L, StockStatus.AVAILABLE, 2L, StockStatus.IN_TRANSIT, 5, MovementType.TRANSFER_DISPATCH),
                        tuple(P2, 1L, StockStatus.AVAILABLE, 2L, StockStatus.IN_TRANSIT, 2, MovementType.TRANSFER_DISPATCH));
        assertThat(orderLines.get(0).getDispatchedQty()).isEqualTo(5);
        assertThat(orderLines.get(1).getDispatchedQty()).isEqualTo(2);
        verify(attachments).attach(OwnerType.TRANSFER_ORDER, 1L, EVIDENCE, 11L, "DISPATCH");
        verify(auditLog).save(argThat(log -> "TRANSFER_ORDER_DISPATCHED".equals(log.getAction())));
        verify(notifications).notifyStoreManagers(eq(2L), eq("TRANSFER_DISPATCHED"), anyString(),
                eq("TRANSFER_ORDER"), eq(1L));
    }

    @Test
    @DisplayName("UTCID02 N: P2 prepared 0, [{P1, 5}, {P2, 0}] -> only P1 moved, P2 dispatched 0")
    void utcid02_zeroPreparedPartMovesZeroAndSavesZero() {
        orderLines.set(1, preparedLine(P2, 3, 0));

        TransferOrderDetailResponse result = service.dispatch(bmKho, 1L, body(P1, 5, P2, 0));

        assertThat(result.status()).isEqualTo(TransferOrderStatus.IN_TRANSIT);
        assertThat(postedMoves()).singleElement().satisfies(move -> {
            assertThat(move.productId()).isEqualTo(P1);
            assertThat(move.quantity()).isEqualTo(5);
        });
        assertThat(orderLines.get(1).getDispatchedQty()).isZero();
    }

    @Test
    @DisplayName("UTCID03 N: preparation task submitted by bm.kho -> warehouseTasks.confirmResult invoked for self-check")
    void utcid03_selfPreparedTaskCallsConfirmResult() {
        preparation = WarehouseTask.assign(TaskType.DISPATCH_PREPARATION, 1L, 1L, 11L, 11L, NOW.minusHours(1));
        preparation.submitResult(NOW.minusMinutes(10));

        TransferOrderDetailResponse result = service.dispatch(bmKho, 1L, body(P1, 5, P2, 2));

        assertThat(result.status()).isEqualTo(TransferOrderStatus.IN_TRANSIT);
        verify(warehouseTasks).confirmResult(bmKho, TaskType.DISPATCH_PREPARATION, 1L);
    }

    @Test
    @DisplayName("UTCID04 A: preparation task still ASSIGNED -> 409 MSG207")
    void utcid04_taskNotSubmittedRefused() {
        preparation = WarehouseTask.assign(TaskType.DISPATCH_PREPARATION, 1L, 1L, 12L, 11L, NOW.minusHours(1));

        assertBusiness(() -> service.dispatch(bmKho, 1L, body(P1, 5, P2, 2)), HttpStatus.CONFLICT, "MSG207");
        assertNothingPosted();
    }

    @Test
    @DisplayName("UTCID05 A: dest BM (bm.cg) -> 403 MSG05")
    void utcid05_destBmForbidden() {
        assertBusiness(() -> service.dispatch(bmCg, 1L, body(P1, 5, P2, 2)), HttpStatus.FORBIDDEN, "MSG05");
        assertNothingPosted();
    }

    @Test
    @DisplayName("UTCID06 A: Owner -> 403 MSG05")
    void utcid06_ownerForbidden() {
        assertBusiness(() -> service.dispatch(owner, 1L, body(P1, 5, P2, 2)), HttpStatus.FORBIDDEN, "MSG05");
        assertNothingPosted();
    }

    @Test
    @DisplayName("UTCID07 A: unknown order 99999 -> 404 MSG175")
    void utcid07_unknownOrderNotFound() {
        assertBusiness(() -> service.dispatch(bmKho, 99999L, body(P1, 5, P2, 2)), HttpStatus.NOT_FOUND, "MSG175");
        assertNothingPosted();
    }

    @Test
    @DisplayName("UTCID08 A: P3 is not on the order -> 400 MSG166")
    void utcid08_unexpectedPartRefused() {
        assertBusiness(() -> service.dispatch(bmKho, 1L, body(P1, 5, P3, 1)), HttpStatus.BAD_REQUEST, "MSG166");
        assertNothingPosted();
    }

    @Test
    @DisplayName("UTCID09 A: body omits P2 -> 400 MSG167")
    void utcid09_missingOrderPartRefused() {
        assertBusiness(() -> service.dispatch(bmKho, 1L, body(P1, 5)), HttpStatus.BAD_REQUEST, "MSG167");
        assertNothingPosted();
    }

    @Test
    @DisplayName("UTCID10 B: [{P1, 4}, {P2, 2}] below prepared 5 -> 400 MSG208")
    void utcid10_belowPreparedRefused() {
        assertBusiness(() -> service.dispatch(bmKho, 1L, body(P1, 4, P2, 2)), HttpStatus.BAD_REQUEST, "MSG208");
        assertNothingPosted();
    }

    @Test
    @DisplayName("UTCID11 B: [{P1, 6}, {P2, 2}] above prepared 5 -> 400 MSG208")
    void utcid11_abovePreparedRefused() {
        assertBusiness(() -> service.dispatch(bmKho, 1L, body(P1, 6, P2, 2)), HttpStatus.BAD_REQUEST, "MSG208");
        assertNothingPosted();
    }

    @Test
    @DisplayName("UTCID12 B: all lines prepared 0, [{P1, 0}, {P2, 0}] -> 400 MSG209")
    void utcid12_allZeroDispatchRefused() {
        orderLines.set(0, preparedLine(P1, 5, 0));
        orderLines.set(1, preparedLine(P2, 3, 0));

        assertBusiness(() -> service.dispatch(bmKho, 1L, body(P1, 0, P2, 0)), HttpStatus.BAD_REQUEST, "MSG209");
        assertNothingPosted();
    }
}
