package fu.hl.g64.motorflow.transfer.unit;

import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyCase;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyResolutionEvent;
import fu.hl.g64.motorflow.discrepancy.entity.enums.ClosureType;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DiscrepancyCaseStatus;
import fu.hl.g64.motorflow.inventory.dto.LotQuantity;
import fu.hl.g64.motorflow.inventory.dto.MovePosting;
import fu.hl.g64.motorflow.inventory.dto.OutPosting;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNoteLine;
import fu.hl.g64.motorflow.sales.helper.PickingGuide;
import fu.hl.g64.motorflow.transfer.dto.TransferOrderDetailResponse;
import fu.hl.g64.motorflow.transfer.entity.TransferOrder;
import fu.hl.g64.motorflow.transfer.entity.TransferOrderLine;
import fu.hl.g64.motorflow.transfer.entity.enums.TransferOrderStatus;
import fu.hl.g64.motorflow.transfer.helper.TransferExcessAcceptance;
import fu.hl.g64.motorflow.transfer.helper.TransferReconciliation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Report 5.1, sheet TransferOrder.close: TransferOrderServiceImpl.close(user, id), UTCID01-18.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class TransferOrderCloseUnitTest extends TransferOrderSheetUnitTestBase {

    private TransferOrder order;
    private TransferOrderLine lineP1;

    @BeforeEach
    void closeData() {
        order = reconciling(null);
        lineP1 = TransferOrderLine.create(1L, P1, 5, null);
        lineP1.recordPrepared(5);
        lineP1.recordDispatched(5);
        figures.put(P1, new TransferReconciliation.Part(5, 5, 0, 0, 0, 0, 0, 0, 0, 0,
                TransferReconciliation.Rules.NONE));
        when(orders.findByIdForUpdate(anyLong())).thenReturn(Optional.empty());
        when(orders.findByIdForUpdate(1L)).thenAnswer(inv -> Optional.of(order));
        when(lines.findByTransferOrderIdOrderByProductId(1L)).thenAnswer(inv -> List.of(lineP1));
        when(lines.openReceiptQty(1L)).thenReturn(List.of());
        when(guide.parts(eq(1L), any(), any())).thenReturn(Map.of(P1,
                new PickingGuide.Part(10, 0, null, null, List.of(), List.of())));
    }

    private static TransferOrder reconciling(Long requestId) {
        TransferOrder o = withId(TransferOrder.create(requestId, 1L, 2L, 1L, NOW.minusHours(5)), 1L);
        o.dispatch(11L, null, null, NOW.minusHours(4));
        return with(o, "status", TransferOrderStatus.RECONCILING);
    }

    private static void markReconciledAndConfirmed(TransferOrder o) {
        with(o, "discrepancyAcknowledgedBy", 21L);
        with(o, "discrepancyAcknowledgedAt", NOW.minusHours(2));
        with(o, "reconciliationConfirmedBy", 11L);
        with(o, "reconciliationConfirmedAt", NOW.minusHours(1));
    }

    @SuppressWarnings("unchecked")
    private List<MovePosting> lastMoves() {
        ArgumentCaptor<List<MovePosting>> moves = ArgumentCaptor.forClass(List.class);
        verify(posting).moveAll(moves.capture());
        return moves.getValue();
    }

    @SuppressWarnings("unchecked")
    private List<OutPosting> lastOuts() {
        ArgumentCaptor<List<OutPosting>> outs = ArgumentCaptor.forClass(List.class);
        verify(posting).takeOutAll(outs.capture());
        return outs.getValue();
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
        verify(posting, never()).takeOutAll(any());
        verify(auditLog, never()).save(any());
    }

    @Test
    @DisplayName("UTCID01 N: Owner closes matched order -> CLOSED, no stock move, task cancelled & notified")
    void utcid01_ownerClosesMatchedOrder() {
        assertClosed(service.close(owner, 1L));
        assertThat(lastMoves()).isEmpty();
        verify(posting, never()).takeOutAll(any());
    }

    @Test
    @DisplayName("UTCID02 N: bm.kho closes matched order -> CLOSED")
    void utcid02_sourceBmClosesMatchedOrder() {
        assertClosed(service.close(bmKho, 1L));
        assertThat(lastMoves()).isEmpty();
    }

    @Test
    @DisplayName("UTCID03 N: short 2 NO_REPLACEMENT reconciled -> moved IN_TRANSIT(2)->AVAILABLE(1) lot 1, case closed")
    void utcid03_noReplacementReturnsTransitToSourceAndClosesCase() {
        markReconciledAndConfirmed(order);
        figures.put(P1, new TransferReconciliation.Part(5, 3, 0, 0, 0, 2, 0, 0, 0, 0,
                new TransferReconciliation.Rules(0, 0, 0, 0, 2, 0, 0, 0, false)));
        when(orders.findTransitLots(1L, 2L)).thenReturn(List.of(transitLot(P1, 1L, 2L)));
        DiscrepancyCase shortCase = withId(DiscrepancyCase.transfer(1L, P1, 2, NOW.minusHours(3)), 11L);
        when(orders.findCases(1L)).thenReturn(List.of(shortCase));
        when(cases.findAllById(any())).thenReturn(List.of(shortCase));
        DiscrepancyResolutionEvent nr = withId(
                DiscrepancyResolutionEvent.noReplacementDecision(11L, 2, "Không cần", 21L, NOW.minusHours(2)), 20L);
        when(events.findPendingNoReplacementForUpdate(1L)).thenReturn(List.of(nr));

        assertClosed(service.close(owner, 1L));

        ArgumentCaptor<List<MovePosting>> cap = ArgumentCaptor.forClass(List.class);
        verify(posting, org.mockito.Mockito.times(2)).moveAll(cap.capture());
        assertThat(cap.getAllValues().get(0)).isEmpty();
        assertThat(cap.getAllValues().get(1)).singleElement().satisfies(m -> {
            assertThat(m.productId()).isEqualTo(P1);
            assertThat(m.fromStoreId()).isEqualTo(2L);
            assertThat(m.fromStatus()).isEqualTo(StockStatus.IN_TRANSIT);
            assertThat(m.toStoreId()).isEqualTo(1L);
            assertThat(m.toStatus()).isEqualTo(StockStatus.AVAILABLE);
            assertThat(m.quantity()).isEqualTo(2);
            assertThat(m.lots()).containsExactly(new LotQuantity(1L, 2));
            assertThat(m.movementType()).isEqualTo(MovementType.TRANSFER_SHORT_RETURNED);
        });
        assertThat(shortCase.getStatus()).isEqualTo(DiscrepancyCaseStatus.CLOSED);
        assertThat(shortCase.getClosureType()).isEqualTo(ClosureType.CLOSED_BY_AGREEMENT);
    }

    @Test
    @DisplayName("UTCID04 N: short 2 undecided reconciled -> written off at store 2 ADJUSTMENT")
    void utcid04_undecidedShortageWrittenOffAsLost() {
        markReconciledAndConfirmed(order);
        figures.put(P1, new TransferReconciliation.Part(5, 3, 0, 0, 0, 2, 0, 0, 0, 0,
                TransferReconciliation.Rules.NONE));
        when(orders.findTransitLots(1L, 2L)).thenReturn(List.of(transitLot(P1, 1L, 2L)));

        assertClosed(service.close(owner, 1L));

        assertThat(lastOuts()).singleElement().satisfies(out -> {
            assertThat(out.storeId()).isEqualTo(2L);
            assertThat(out.productId()).isEqualTo(P1);
            assertThat(out.fromStatus()).isEqualTo(StockStatus.IN_TRANSIT);
            assertThat(out.quantity()).isEqualTo(2);
            assertThat(out.movementType()).isEqualTo(MovementType.ADJUSTMENT);
            assertThat(out.reason()).isEqualTo("Mất khi điều chuyển");
        });
    }

    @Test
    @DisplayName("UTCID05 N: excess 1 already accepted by Owner before close -> CLOSED, no extra stock move on close")
    void utcid05_alreadyAcceptedExcessHasNoExtraMovementOnClose() {
        figures.put(P1, new TransferReconciliation.Part(5, 5, 1, 0, 0, 0, 0, 0, 0, 0,
                TransferReconciliation.Rules.NONE));

        assertClosed(service.close(owner, 1L));

        assertThat(lastMoves()).isEmpty();
        verify(posting, never()).takeOutAll(any());
    }

    @Test
    @DisplayName("UTCID06 N: excess 2 awaiting Owner, store 1 sellable 10 -> excessAcceptance.accept invoked on close")
    void utcid06_pendingExcessAutoAcceptedOnClose() {
        GoodsReceiptNoteLine pendingLine = withId(GoodsReceiptNoteLine.transfer(11L, P1, 5), 101L);
        pendingLine.record(5, 7, 0, 0, null, null, null);
        pendingLine.settleTransferExcess(2);
        List<GoodsReceiptNoteLine> pendingLines = List.of(pendingLine);
        figures.put(P1, new TransferReconciliation.Part(5, 5, 2, 0, 0, 0, 0, 0, 2, 0,
                TransferReconciliation.Rules.NONE));
        when(excessAcceptance.pending(1L)).thenReturn(pendingLines);
        when(excessAcceptance.check(order, pendingLines)).thenReturn(null);

        assertClosed(service.close(owner, 1L));

        verify(excessAcceptance).accept(eq(order), eq(pendingLines), eq(1L), anyString());
    }

    @Test
    @DisplayName("UTCID07 B: excess 2 awaiting Owner, store 1 sellable 1 -> 409 MSG339, order not closed")
    void utcid07_insufficientSourceSellableForPendingExcessRefused() {
        GoodsReceiptNoteLine pendingLine = withId(GoodsReceiptNoteLine.transfer(11L, P1, 5), 101L);
        pendingLine.record(5, 7, 0, 0, null, null, null);
        pendingLine.settleTransferExcess(2);
        List<GoodsReceiptNoteLine> pendingLines = List.of(pendingLine);
        figures.put(P1, new TransferReconciliation.Part(5, 5, 2, 0, 0, 0, 0, 0, 2, 0,
                TransferReconciliation.Rules.NONE));
        when(excessAcceptance.pending(1L)).thenReturn(pendingLines);
        when(excessAcceptance.check(order, pendingLines))
                .thenReturn(new TransferExcessAcceptance.Refusal("MSG339", "P1", 1, 2));

        assertBusiness(() -> service.close(owner, 1L), HttpStatus.CONFLICT, "MSG339");
        assertNotClosed();
        verify(excessAcceptance, never()).accept(any(), any(), anyLong(), anyString());
    }

    @Test
    @DisplayName("UTCID08 N: order for RR-3 closes -> replenishments.closeIfDone invoked")
    void utcid08_closesLinkedReplenishmentRequestIfDone() {
        order = reconciling(3L);

        assertClosed(service.close(owner, 1L));
        verify(replenishments).closeIfDone(owner, 3L, "TRANSFER_ORDER_CLOSED");
    }

    @Test
    @DisplayName("UTCID09 A: short 2 undecided, reconciliation not sent -> 409 MSG336")
    void utcid09_unacknowledgedDiscrepancyRefused() {
        figures.put(P1, new TransferReconciliation.Part(5, 3, 0, 0, 0, 2, 0, 0, 0, 0,
                TransferReconciliation.Rules.NONE));

        assertBusiness(() -> service.close(owner, 1L), HttpStatus.CONFLICT, "MSG336");
        assertNotClosed();
    }

    @Test
    @DisplayName("UTCID10 A: short 2, reconciliation sent, not confirmed by store 1 -> 409 MSG363")
    void utcid10_unconfirmedReconciliationRefused() {
        with(order, "discrepancyAcknowledgedBy", 21L);
        with(order, "discrepancyAcknowledgedAt", NOW.minusHours(1));
        figures.put(P1, new TransferReconciliation.Part(5, 3, 0, 0, 0, 2, 0, 0, 0, 0,
                TransferReconciliation.Rules.NONE));

        assertBusiness(() -> service.close(owner, 1L), HttpStatus.CONFLICT, "MSG363");
        assertNotClosed();
    }

    @Test
    @DisplayName("UTCID11 A: bm.kho tries to close once reconciliation was sent -> 403 MSG05")
    void utcid11_sourceBmCannotCloseAfterReconciliationSent() {
        with(order, "discrepancyAcknowledgedBy", 21L);
        with(order, "discrepancyAcknowledgedAt", NOW.minusHours(1));

        assertBusiness(() -> service.close(bmKho, 1L), HttpStatus.FORBIDDEN, "MSG05");
        assertNotClosed();
    }

    @Test
    @DisplayName("UTCID12 A: wrong item 1 unresolved -> 409 MSG342")
    void utcid12_unresolvedWrongItemRefused() {
        markReconciledAndConfirmed(order);
        figures.put(P1, new TransferReconciliation.Part(5, 5, 0, 0, 0, 0, 0, 0, 0, 0,
                new TransferReconciliation.Rules(1, 0, 0, 0, 0, 0, 0, 0, false)));

        assertBusiness(() -> service.close(owner, 1L), HttpStatus.CONFLICT, "MSG342");
        assertNotClosed();
    }

    @Test
    @DisplayName("UTCID13 A: pending return/adjustment request in progress -> 409 MSG340")
    void utcid13_pendingClaimsRefused() {
        when(reconciliation.pendingClaims(1L)).thenReturn(Map.of(P1, 1L));

        assertBusiness(() -> service.close(owner, 1L), HttpStatus.CONFLICT, "MSG340");
        assertNotClosed();
    }

    @Test
    @DisplayName("UTCID14 A: short 2 LATE_DELIVERY not arrived -> 409 MSG348")
    void utcid14_pendingLateDeliveryRefused() {
        markReconciledAndConfirmed(order);
        figures.put(P1, new TransferReconciliation.Part(5, 3, 0, 0, 0, 2, 0, 0, 0, 0,
                new TransferReconciliation.Rules(0, 0, 0, 0, 0, 0, 2, 0, false)));

        assertBusiness(() -> service.close(owner, 1L), HttpStatus.CONFLICT, "MSG348");
        assertNotClosed();
    }

    @Test
    @DisplayName("UTCID15 A: open receipt expecting P1 x2 -> 409 MSG225")
    void utcid15_openReceiptRefused() {
        markReconciledAndConfirmed(order);
        when(lines.openReceiptQty(1L)).thenReturn(List.of(qty(P1, 2L)));

        assertBusiness(() -> service.close(owner, 1L), HttpStatus.CONFLICT, "MSG225");
        assertNotClosed();
    }

    @Test
    @DisplayName("UTCID16 A: bm.cg (receiving store BM) -> 403 MSG05")
    void utcid16_destBmForbidden() {
        assertBusiness(() -> service.close(bmCg, 1L), HttpStatus.FORBIDDEN, "MSG05");
        assertNotClosed();
    }

    @Test
    @DisplayName("UTCID17 A: order still IN_TRANSIT -> 409 MSG29")
    void utcid17_inTransitOrderRefused() {
        with(order, "status", TransferOrderStatus.IN_TRANSIT);

        assertBusiness(() -> service.close(owner, 1L), HttpStatus.CONFLICT, "MSG29");
        assertNotClosed();
    }

    @Test
    @DisplayName("UTCID18 A: order 99999 not found -> 404 MSG175")
    void utcid18_unknownOrderNotFound() {
        assertBusiness(() -> service.close(owner, 99999L), HttpStatus.NOT_FOUND, "MSG175");
        assertNotClosed();
    }
}
