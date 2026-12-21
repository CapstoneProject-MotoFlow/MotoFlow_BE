package fu.hl.g64.motorflow.transfer.unit;

import fu.hl.g64.motorflow.account.entity.enums.AccountStatus;
import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyCase;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyResolutionEvent;
import fu.hl.g64.motorflow.discrepancy.entity.enums.ClosureType;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DiscrepancyCaseStatus;
import fu.hl.g64.motorflow.discrepancy.entity.enums.ResolutionType;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyCaseRepository;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyResolutionEventRepository;
import fu.hl.g64.motorflow.inventory.dto.LotQuantity;
import fu.hl.g64.motorflow.inventory.dto.OutPosting;
import fu.hl.g64.motorflow.inventory.dto.SplitMovePosting;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.inventory.service.InventoryPostingService;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.operation.repository.WarehouseTaskRepository;
import fu.hl.g64.motorflow.operation.service.AttachmentService;
import fu.hl.g64.motorflow.operation.service.NotificationService;
import fu.hl.g64.motorflow.operation.service.WarehouseTaskService;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNote;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNoteLine;
import fu.hl.g64.motorflow.receiving.entity.enums.ExcessDecision;
import fu.hl.g64.motorflow.receiving.entity.enums.GoodsReceiptNoteStatus;
import fu.hl.g64.motorflow.receiving.entity.enums.ReceiptType;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteLineRepository;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteRepository;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.enums.StoreStatus;
import fu.hl.g64.motorflow.store.helper.StoreScope;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import fu.hl.g64.motorflow.transfer.dto.TransferReceiptResponse;
import fu.hl.g64.motorflow.transfer.entity.TransferOrder;
import fu.hl.g64.motorflow.transfer.entity.TransferOrderLine;
import fu.hl.g64.motorflow.transfer.entity.enums.TransferOrderStatus;
import fu.hl.g64.motorflow.transfer.helper.TransferReconciliation;
import fu.hl.g64.motorflow.transfer.repository.TransferOrderLineRepository;
import fu.hl.g64.motorflow.transfer.repository.TransferOrderRepository;
import fu.hl.g64.motorflow.transfer.service.impl.TransferReceiptServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.CLOCK;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.account;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.product;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.store;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Report 5.1, sheet TransferReceipt.confirm: TransferReceiptServiceImpl.confirm(user, transferOrderId, receiptId),
 * UTCID01-12.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@TestMethodOrder(MethodOrderer.MethodName.class)
class TransferReceiptConfirmUnitTest {

    private static final long P1 = 1L;

    @Mock TransferOrderRepository orders;
    @Mock TransferOrderLineRepository orderLines;
    @Mock GoodsReceiptNoteRepository receipts;
    @Mock GoodsReceiptNoteLineRepository receiptLines;
    @Mock DiscrepancyCaseRepository cases;
    @Mock DiscrepancyResolutionEventRepository events;
    @Mock ProductRepository products;
    @Mock StoreRepository stores;
    @Mock UserAccountRepository users;
    @Mock TransferReconciliation reconciliation;
    @Mock InventoryPostingService posting;
    @Mock WarehouseTaskRepository tasks;
    @Mock WarehouseTaskService warehouseTasks;
    @Mock AuditLogRepository auditLog;
    @Mock NotificationService notifications;
    @Mock AttachmentService attachments;

    private TransferReceiptServiceImpl service;

    private final AuthenticatedUser owner = auth(1L, Role.OWNER, null);
    private final AuthenticatedUser bmKho = auth(11L, Role.BRANCH_MANAGER, 1L);
    private final AuthenticatedUser bmCg = auth(21L, Role.BRANCH_MANAGER, 2L);

    private TransferOrder order1;
    private GoodsReceiptNote receipt11;
    private final Map<Long, GoodsReceiptNote> allReceipts = new HashMap<>();
    private final Map<Long, List<GoodsReceiptNoteLine>> linesOf = new HashMap<>();
    private final Map<Long, TransferReconciliation.Part> figures = new HashMap<>();
    private final List<DiscrepancyCase> orderCases = new ArrayList<>();
    private final List<TransferOrderRepository.TransitLotOfPart> transitLots = new ArrayList<>();

    @BeforeEach
    void confirmData() {
        service = new TransferReceiptServiceImpl(orders, orderLines, receipts, receiptLines, cases, events, products,
                stores, new StoreScope(stores), users, reconciliation, posting, tasks, warehouseTasks, auditLog,
                notifications, attachments, CLOCK);

        order1 = withId(TransferOrder.create(null, 1L, 2L, 1L, NOW.minusDays(1)), 1L);
        order1.dispatch(11L, "Anh Tuấn", "29C-123.45", NOW.minusHours(5));

        receipt11 = withId(GoodsReceiptNote.transfer(ReceiptType.TRANSFER_IN, 1L, NOW.minusHours(2)), 11L);
        receipt11.submitResult(22L, null, null, NOW.minusHours(1));
        allReceipts.clear();
        allReceipts.put(11L, receipt11);

        linesOf.clear();
        linesOf.put(11L, List.of(recorded(11L, 101L, P1, 5, 5, 0, 0)));

        figures.clear();
        figures.put(P1, new TransferReconciliation.Part(5, 5, 0, 0, 0, 0, 0, 0, 0, 0,
                TransferReconciliation.Rules.NONE));
        orderCases.clear();
        transitLots.clear();
        transitLots.add(TransferOrderSheetUnitTestBase.transitLot(P1, 1L, 5L));

        TransferOrderLine toLine = TransferOrderLine.create(1L, P1, 5, null);
        toLine.recordPrepared(5);
        toLine.recordDispatched(5);

        when(orders.findByIdForUpdate(anyLong())).thenReturn(Optional.empty());
        when(orders.findByIdForUpdate(1L)).thenAnswer(inv -> Optional.of(order1));
        when(orders.findById(1L)).thenAnswer(inv -> Optional.of(order1));
        when(orderLines.findByTransferOrderIdOrderByProductId(1L)).thenReturn(List.of(toLine));
        when(orders.findTransitLots(1L, 2L)).thenAnswer(inv -> List.copyOf(transitLots));
        when(orders.findCases(1L)).thenAnswer(inv -> List.copyOf(orderCases));

        when(receipts.findByIdForUpdate(anyLong()))
                .thenAnswer(inv -> Optional.ofNullable(allReceipts.get(inv.<Long>getArgument(0))));
        when(receiptLines.findByGoodsReceiptNoteIdOrderByIdAsc(anyLong()))
                .thenAnswer(inv -> linesOf.getOrDefault(inv.<Long>getArgument(0), List.of()));

        when(products.findAllById(any())).thenReturn(List.of(product(P1, "P1", ProductStatus.ACTIVE)));
        when(stores.findByIsCentralTrue()).thenReturn(Optional.of(store(1L, StoreStatus.ACTIVE, true)));
        when(users.findByRoleAndStatus(Role.OWNER, AccountStatus.ACTIVE))
                .thenReturn(List.of(account(1L, Role.OWNER, null)));
        when(users.findByRoleAndStoreIdAndStatus(Role.BRANCH_MANAGER, 1L, AccountStatus.ACTIVE))
                .thenReturn(List.of(account(11L, Role.BRANCH_MANAGER, 1L)));
        when(users.findById(anyLong())).thenAnswer(inv -> Optional.of(account(inv.getArgument(0), Role.BRANCH_MANAGER, 2L)));

        when(reconciliation.byProduct(eq(1L), any())).thenReturn(figures);
        when(cases.save(any())).thenAnswer(inv -> {
            DiscrepancyCase c = inv.getArgument(0);
            if (c.getId() == null) {
                withId(c, 50L + orderCases.size());
            }
            orderCases.add(c);
            return c;
        });
        when(events.findPendingForUpdateOfParts(anyLong(), any(), any())).thenReturn(List.of());
        when(events.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(auditLog.findByEntityTypeAndEntityIdAndActionInOrderByOccurredAtDescIdDesc(any(), any(), any()))
                .thenReturn(List.of());
        when(attachments.list(any(), anyLong())).thenReturn(List.of());
    }

    private static GoodsReceiptNoteLine recorded(long receiptId, long lineId, long productId,
                                                 int document, int delivered, int wrong, int damaged) {
        GoodsReceiptNoteLine line = withId(GoodsReceiptNoteLine.transfer(receiptId, productId, document), lineId);
        line.record(document, delivered, wrong, damaged, null, null, null);
        return line;
    }

    @SuppressWarnings("unchecked")
    private List<SplitMovePosting> postedSplitMoves() {
        ArgumentCaptor<List<SplitMovePosting>> cap = ArgumentCaptor.forClass(List.class);
        verify(posting).moveToStatusesAll(cap.capture());
        return cap.getValue();
    }

    @SuppressWarnings("unchecked")
    private List<OutPosting> postedOutMoves() {
        ArgumentCaptor<List<OutPosting>> cap = ArgumentCaptor.forClass(List.class);
        verify(posting).takeOutAll(cap.capture());
        return cap.getValue();
    }

    private void assertRefused(AuthenticatedUser user, long orderId, long receiptId, HttpStatus status, String code) {
        assertBusiness(() -> service.confirm(user, orderId, receiptId), status, code);
        verify(posting, never()).moveToStatusesAll(anyList());
        verify(posting, never()).takeOutAll(anyList());
    }

    @Test
    @DisplayName("UTCID01 N: P1 passed 5 -> receipt CONFIRMED, order RECONCILING, lot 1 to AVAILABLE, owner notified")
    void utcid01_fullPassedMovesToAvailableAndReconciling() {
        TransferReceiptResponse res = service.confirm(bmCg, 1L, 11L);

        assertThat(res.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        assertThat(order1.getStatus()).isEqualTo(TransferOrderStatus.RECONCILING);
        assertThat(postedSplitMoves()).singleElement().satisfies(m -> {
            assertThat(m.productId()).isEqualTo(P1);
            assertThat(m.fromStoreId()).isEqualTo(2L);
            assertThat(m.fromStatus()).isEqualTo(StockStatus.IN_TRANSIT);
            assertThat(m.toStoreId()).isEqualTo(2L);
            assertThat(m.toQuantities()).containsEntry(StockStatus.AVAILABLE, 5);
            assertThat(m.lots()).containsExactly(new LotQuantity(1L, 5));
            assertThat(m.movementType()).isEqualTo(MovementType.TRANSFER_RECEIPT);
        });
        assertThat(postedOutMoves()).isEmpty();
        verify(warehouseTasks).confirmResult(bmCg, TaskType.INSPECTION, 11L);
        verify(notifications).notify(eq(1L), eq("TRANSFER_RECEIVED"), anyString(), eq("TRANSFER_ORDER"), eq(1L));
        verify(cases, never()).save(any());
    }

    @Test
    @DisplayName("UTCID02 N: P1 passed 3, damaged 2 -> 3 AVAILABLE, 2 written off IN_TRANSIT, case damaged 2")
    void utcid02_damagedWrittenOffAndRecordedOnCase() {
        linesOf.put(11L, List.of(recorded(11L, 101L, P1, 5, 5, 0, 2)));
        figures.put(P1, new TransferReconciliation.Part(5, 5, 0, 0, 0, 0, 2, 0, 0, 0,
                TransferReconciliation.Rules.NONE));

        TransferReceiptResponse res = service.confirm(bmCg, 1L, 11L);

        assertThat(res.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        assertThat(order1.getStatus()).isEqualTo(TransferOrderStatus.RECONCILING);
        assertThat(postedSplitMoves()).singleElement().satisfies(m -> {
            assertThat(m.toQuantities()).containsEntry(StockStatus.AVAILABLE, 3);
            assertThat(m.lots()).containsExactly(new LotQuantity(1L, 3));
        });
        assertThat(postedOutMoves()).singleElement().satisfies(out -> {
            assertThat(out.storeId()).isEqualTo(2L);
            assertThat(out.fromStatus()).isEqualTo(StockStatus.IN_TRANSIT);
            assertThat(out.quantity()).isEqualTo(2);
            assertThat(out.lots()).containsExactly(new LotQuantity(1L, 2));
            assertThat(out.movementType()).isEqualTo(MovementType.ADJUSTMENT);
            assertThat(out.reason()).isEqualTo("Hỏng khi nhận điều chuyển");
        });
        assertThat(orderCases).singleElement().satisfies(c -> assertThat(c.getDamagedQty()).isEqualTo(2));
    }

    @Test
    @DisplayName("UTCID03 N: P1 passed 3 (short 2) -> order RECONCILING, case short 2, owner & bm.kho notified")
    void utcid03_shortageOpensCaseAndNotifiesCoordinators() {
        linesOf.put(11L, List.of(recorded(11L, 101L, P1, 5, 3, 0, 0)));
        figures.put(P1, new TransferReconciliation.Part(5, 3, 0, 0, 0, 2, 0, 0, 0, 0,
                TransferReconciliation.Rules.NONE));

        TransferReceiptResponse res = service.confirm(bmCg, 1L, 11L);

        assertThat(res.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        assertThat(order1.getStatus()).isEqualTo(TransferOrderStatus.RECONCILING);
        assertThat(orderCases).singleElement().satisfies(c -> assertThat(c.getShortQty()).isEqualTo(2));
        verify(notifications).notify(eq(1L), eq("TRANSFER_DISCREPANCY"), anyString(), eq("TRANSFER_ORDER"), eq(1L));
        verify(notifications).notify(eq(11L), eq("TRANSFER_DISCREPANCY"), anyString(), eq("TRANSFER_ORDER"), eq(1L));
    }

    @Test
    @DisplayName("UTCID04 N: P1 passed 6 (excess 1) -> 5 AVAILABLE, owner notified TRANSFER_EXCESS_RECEIVED, case opened")
    void utcid04_excessMovesDispatchedAndNotifiesOwners() {
        GoodsReceiptNoteLine excessLine = recorded(11L, 101L, P1, 5, 6, 0, 0);
        excessLine.settleTransferExcess(1);
        linesOf.put(11L, List.of(excessLine));
        figures.put(P1, new TransferReconciliation.Part(5, 5, 1, 0, 0, 0, 0, 0, 1, 0,
                TransferReconciliation.Rules.NONE));

        TransferReceiptResponse res = service.confirm(bmCg, 1L, 11L);

        assertThat(res.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        assertThat(order1.getStatus()).isEqualTo(TransferOrderStatus.RECONCILING);
        assertThat(excessLine.getExcessDecision()).isEqualTo(ExcessDecision.AWAITING_OWNER);
        assertThat(postedSplitMoves()).singleElement()
                .satisfies(m -> assertThat(m.toQuantities()).containsEntry(StockStatus.AVAILABLE, 5));
        verify(notifications).notifyOwners(eq("TRANSFER_EXCESS_RECEIVED"), anyString(), eq("TRANSFER_ORDER"), eq(1L));
        assertThat(orderCases).hasSize(1);
    }

    @Test
    @DisplayName("UTCID05 N: P1 passed 5, wrongItemQty 1 -> wrong not stocked, case wrong 1, store 1 BM notified")
    void utcid05_wrongItemNotStockedAndNotifiesSourceManagers() {
        GoodsReceiptNoteLine wrongLine = recorded(11L, 101L, P1, 5, 6, 1, 0);
        linesOf.put(11L, List.of(wrongLine));
        figures.put(P1, new TransferReconciliation.Part(5, 5, 0, 0, 0, 0, 0, 0, 0, 0,
                new TransferReconciliation.Rules(1, 0, 0, 0, 0, 0, 0, 0, false)));

        TransferReceiptResponse res = service.confirm(bmCg, 1L, 11L);

        assertThat(res.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        assertThat(order1.getStatus()).isEqualTo(TransferOrderStatus.RECONCILING);
        assertThat(postedSplitMoves()).singleElement()
                .satisfies(m -> assertThat(m.toQuantities()).containsEntry(StockStatus.AVAILABLE, 5));
        assertThat(orderCases).singleElement().satisfies(c -> assertThat(c.getWrongItemQty()).isEqualTo(1));
        verify(notifications).notifyStoreManagers(eq(1L), eq("TRANSFER_WRONG_ITEM"), anyString(),
                eq("TRANSFER_ORDER"), eq(1L));
    }

    @Test
    @DisplayName("UTCID06 N: Receipt 12 arrives P1 passed 2 settling LATE_DELIVERY 2 -> case closed ALL_SETTLED")
    void utcid06_lateDeliverySettledAndClosesCase() {
        with(order1, "status", TransferOrderStatus.RECONCILING);
        when(reconciliation.receiptLimits(eq(order1), any(), any())).thenReturn(
                Map.of(P1, new TransferReconciliation.ReceiptLimit(2, 0, 0)));
        GoodsReceiptNote receipt12 = withId(GoodsReceiptNote.transfer(ReceiptType.TRANSFER_IN, 1L, NOW.minusHours(1)), 12L);
        receipt12.submitResult(22L, null, null, NOW.minusMinutes(10));
        allReceipts.put(12L, receipt12);
        linesOf.put(12L, List.of(recorded(12L, 102L, P1, 2, 2, 0, 0)));

        transitLots.clear();
        transitLots.add(TransferOrderSheetUnitTestBase.transitLot(P1, 1L, 2L));
        DiscrepancyCase shortCase = withId(DiscrepancyCase.transfer(1L, P1, 2, NOW.minusHours(2)), 50L);
        orderCases.add(shortCase);
        DiscrepancyResolutionEvent lateEvent = withId(
                DiscrepancyResolutionEvent.lateDeliveryDecision(50L, 2, null, 21L, NOW.minusHours(2)), 80L);
        when(events.findPendingForUpdateOfParts(1L, java.util.Set.of(P1), ResolutionType.LATE_DELIVERY_RECEIVED))
                .thenReturn(List.of(lateEvent));
        figures.put(P1, new TransferReconciliation.Part(5, 5, 0, 0, 0, 0, 0, 0, 0, 0,
                TransferReconciliation.Rules.NONE));

        TransferReceiptResponse res = service.confirm(bmCg, 1L, 12L);

        assertThat(res.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        assertThat(lateEvent.isConfirmed()).isTrue();
        assertThat(lateEvent.getQuantity()).isEqualTo(2);
        assertThat(lateEvent.getGoodsReceiptNoteId()).isEqualTo(12L);
        assertThat(shortCase.getStatus()).isEqualTo(DiscrepancyCaseStatus.CLOSED);
        assertThat(shortCase.getClosureType()).isEqualTo(ClosureType.ALL_SETTLED);
    }

    @Test
    @DisplayName("UTCID07 A: receipt AWAITING_INSPECTION -> 409 MSG29")
    void utcid07_awaitingInspectionRefused() {
        with(receipt11, "status", GoodsReceiptNoteStatus.AWAITING_INSPECTION);

        assertRefused(bmCg, 1L, 11L, HttpStatus.CONFLICT, "MSG29");
    }

    @Test
    @DisplayName("UTCID08 A: order CLOSED -> 409 MSG29")
    void utcid08_closedOrderRefused() {
        with(order1, "status", TransferOrderStatus.RECONCILING);
        order1.close(1L, NOW.minusMinutes(30));

        assertRefused(bmCg, 1L, 11L, HttpStatus.CONFLICT, "MSG29");
    }

    @Test
    @DisplayName("UTCID09 A: bm.kho (store 1) tries to confirm destination receipt -> 403 MSG05")
    void utcid09_sourceBmForbidden() {
        assertRefused(bmKho, 1L, 11L, HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID10 A: Owner tries to confirm transfer receipt -> 403 MSG05")
    void utcid10_ownerForbidden() {
        assertRefused(owner, 1L, 11L, HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID11 A: transferOrderId 99999 -> 404 MSG175")
    void utcid11_unknownOrderNotFound() {
        assertRefused(bmCg, 99999L, 11L, HttpStatus.NOT_FOUND, "MSG175");
    }

    @Test
    @DisplayName("UTCID12 A: unknown receiptId 21 -> 404 MSG132")
    void utcid12_unknownReceiptNotFound() {
        assertRefused(bmCg, 1L, 21L, HttpStatus.NOT_FOUND, "MSG132");
    }
}
