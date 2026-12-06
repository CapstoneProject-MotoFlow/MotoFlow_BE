package fu.hl.g64.motorflow.receiving.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.common.config.HouseholdProperties;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyCase;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyResolutionEvent;
import fu.hl.g64.motorflow.discrepancy.entity.enums.ResolutionType;
import fu.hl.g64.motorflow.discrepancy.helper.DiscrepancySettlement;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyCaseRepository;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyResolutionEventRepository;
import fu.hl.g64.motorflow.inventory.repository.LotRepository;
import fu.hl.g64.motorflow.inventory.repository.StockBalanceRepository;
import fu.hl.g64.motorflow.inventory.service.InventoryPostingService;
import fu.hl.g64.motorflow.operation.repository.WarehouseTaskRepository;
import fu.hl.g64.motorflow.operation.service.AttachmentService;
import fu.hl.g64.motorflow.operation.service.NotificationService;
import fu.hl.g64.motorflow.operation.service.WarehouseTaskService;
import fu.hl.g64.motorflow.partner.entity.Supplier;
import fu.hl.g64.motorflow.partner.repository.SupplierRepository;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNote;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNoteLine;
import fu.hl.g64.motorflow.receiving.entity.PurchaseOrder;
import fu.hl.g64.motorflow.receiving.entity.PurchaseOrderLine;
import fu.hl.g64.motorflow.receiving.entity.enums.GoodsReceiptNoteStatus;
import fu.hl.g64.motorflow.receiving.entity.enums.PurchaseOrderStatus;
import fu.hl.g64.motorflow.receiving.helper.GoodsReceiptViews;
import fu.hl.g64.motorflow.receiving.helper.PurchaseOrderReceiving;
import fu.hl.g64.motorflow.receiving.helper.ReceivingLedger;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteLineRepository;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteRepository;
import fu.hl.g64.motorflow.receiving.repository.PurchaseOrderLineRepository;
import fu.hl.g64.motorflow.receiving.repository.PurchaseOrderRepository;
import java.time.LocalDate;
import java.util.Objects;
import fu.hl.g64.motorflow.receiving.service.impl.GoodsReceiptServiceImpl;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.enums.StoreStatus;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import fu.hl.g64.motorflow.transfer.service.ReplenishmentRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.CLOCK;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.product;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.store;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * Report 5.1 sheet base for GoodsReceiptServiceImpl (clock 2026-11-27 10:00).
 * Store 2 ACTIVE, supplier 1, parts P1 and P2; PO 1 (P1 x10 @ 60,000, P2 x5 @ 25,000) and PO 2 (P1 x10 @ 60,000 for
 * replenishment request 1).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
abstract class GoodsReceiptSheetUnitTestBase {

    static final long P1 = 1, P2 = 2;

    @Mock WarehouseTaskRepository tasks;
    @Mock GoodsReceiptNoteRepository receipts;
    @Mock GoodsReceiptNoteLineRepository receiptLines;
    @Mock PurchaseOrderRepository orders;
    @Mock PurchaseOrderLineRepository orderLines;
    @Mock SupplierRepository suppliers;
    @Mock DiscrepancyCaseRepository discrepancies;
    @Mock DiscrepancyResolutionEventRepository events;
    @Mock LotRepository lots;
    @Mock StockBalanceRepository stockBalances;
    @Mock ProductRepository products;
    @Mock StoreRepository stores;
    @Mock UserAccountRepository users;
    @Mock WarehouseTaskService warehouseTasks;
    @Mock InventoryPostingService posting;
    @Mock AttachmentService attachments;
    @Mock NotificationService notifications;
    @Mock AuditLogRepository auditLog;
    @Mock ReceivingLedger ledger;
    @Mock PurchaseOrderReceiving purchaseOrderReceiving;
    @Mock DiscrepancySettlement settlement;
    @Mock ReplenishmentRequestService replenishments;

    GoodsReceiptServiceImpl service;
    final AuthenticatedUser owner = auth(1, Role.OWNER, null);
    final AuthenticatedUser manager2 = auth(21, Role.BRANCH_MANAGER, 2L);
    final AuthenticatedUser manager3 = auth(31, Role.BRANCH_MANAGER, 3L);
    final AuthenticatedUser staff22 = auth(22, Role.STAFF, 2L);
    final AuthenticatedUser staff23 = auth(23, Role.STAFF, 2L);

    PurchaseOrder po1, po2;
    final Map<Long, PurchaseOrder> allOrders = new HashMap<>();
    final Map<Long, GoodsReceiptNote> allReceipts = new HashMap<>();
    final Map<Long, List<GoodsReceiptNoteLine>> linesByReceipt = new HashMap<>();
    final Map<Long, Map<Long, Integer>> orderedByOrder = new HashMap<>();
    final Map<Long, Map<Long, Integer>> outstandingByOrder = new HashMap<>();
    final List<DiscrepancyCase> openedCases = new ArrayList<>();
    final List<DiscrepancyResolutionEvent> replacements = new ArrayList<>();
    final Map<Long, Product> parts = new HashMap<>();
    long nextCaseId = 10;

    @BeforeEach
    void baseData() {
        GoodsReceiptViews views = new GoodsReceiptViews(orders, receiptLines, discrepancies, events, lots,
                stockBalances, products, suppliers, stores, users, tasks, attachments, ledger, settlement);
        service = new GoodsReceiptServiceImpl(tasks, receipts, receiptLines, orders, orderLines, suppliers,
                discrepancies, events, lots, warehouseTasks, posting, attachments, notifications, auditLog, ledger,
                purchaseOrderReceiving, settlement, views, replenishments,
                new HouseholdProperties(null, LocalDate.of(2026, 1, 1)), CLOCK);

        po1 = withId(PurchaseOrder.create(1L, 2L, null, null, 1L, NOW.minusDays(3)), 1L);
        with(po1, "status", PurchaseOrderStatus.RECEIVING);
        allOrders.put(1L, po1);
        orderedByOrder.put(1L, Map.of(P1, 10, P2, 5));
        outstandingByOrder.put(1L, new LinkedHashMap<>(Map.of(P1, 10, P2, 5)));

        po2 = withId(PurchaseOrder.create(1L, 2L, null, null, 1L, NOW.minusDays(3)), 2L);
        with(po2, "status", PurchaseOrderStatus.RECEIVING);
        with(po2, "replenishmentRequestId", 1L);
        allOrders.put(2L, po2);
        orderedByOrder.put(2L, Map.of(P1, 10));
        outstandingByOrder.put(2L, new LinkedHashMap<>(Map.of(P1, 4)));

        parts.put(P1, product(P1, "P1", ProductStatus.ACTIVE));
        parts.put(P2, product(P2, "P2", ProductStatus.ACTIVE));

        when(orders.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(allOrders.get(inv.<Long>getArgument(0))));
        when(orders.findByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(allOrders.get(inv.<Long>getArgument(0))));
        when(orderLines.findByPurchaseOrderIdOrderByIdAsc(1L)).thenReturn(List.of(
                withId(PurchaseOrderLine.create(1L, P1, 10, 60_000L), 1L),
                withId(PurchaseOrderLine.create(1L, P2, 5, 25_000L), 2L)));
        when(orderLines.findByPurchaseOrderIdOrderByIdAsc(2L)).thenReturn(List.of(
                withId(PurchaseOrderLine.create(2L, P1, 10, 60_000L), 3L)));
        when(ledger.of(anyLong())).thenAnswer(inv -> standing(inv.getArgument(0)));
        when(suppliers.findById(1L)).thenReturn(Optional.of(withId(Supplier.create("NCC-01", "Minh Phat", null, null,
                null, null, NOW), 1L)));
        when(stores.findById(2L)).thenReturn(Optional.of(store(2, StoreStatus.ACTIVE, false)));
        when(products.findAllById(any())).thenAnswer(inv -> {
            List<Product> found = new ArrayList<>();
            ((Iterable<Long>) inv.getArgument(0)).forEach(id -> {
                if (parts.containsKey(id)) {
                    found.add(parts.get(id));
                }
            });
            return found;
        });

        when(receipts.findByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(allReceipts.get(inv.<Long>getArgument(0))));
        when(receipts.findPurchaseOrderIdOf(anyLong())).thenAnswer(inv -> Optional.ofNullable(allReceipts.get(inv.<Long>getArgument(0)))
                .map(GoodsReceiptNote::getPurchaseOrderId));
        when(receiptLines.findByGoodsReceiptNoteIdOrderByIdAsc(anyLong())).thenAnswer(inv ->
                List.copyOf(linesByReceipt.getOrDefault(inv.<Long>getArgument(0), List.of())));
        when(events.findByGoodsReceiptNoteIdAndResolutionTypeOrderByIdAsc(anyLong(), eq(ResolutionType.REPLACEMENT_RECEIVED)))
                .thenAnswer(inv -> replacements.stream()
                        .filter(e -> Objects.equals(e.getGoodsReceiptNoteId(), inv.getArgument(0)))
                        .toList());
        when(discrepancies.saveAll(any())).thenAnswer(inv -> {
            ((Iterable<DiscrepancyCase>) inv.getArgument(0)).forEach(c -> {
                if (c.getId() == null) {
                    withId(c, nextCaseId++);
                }
                openedCases.add(c);
            });
            return List.of();
        });
        when(discrepancies.save(any())).thenAnswer(inv -> {
            DiscrepancyCase c = inv.getArgument(0);
            if (c.getId() == null) {
                withId(c, nextCaseId++);
            }
            openedCases.add(c);
            return c;
        });
        when(discrepancies.countOpenByReceipt(anyList())).thenAnswer(inv -> {
            List<Long> ids = inv.getArgument(0);
            long count = openedCases.stream().filter(c -> ids.contains(c.getGoodsReceiptNoteId()) && c.isOpen()).count();
            return count == 0 ? List.of() : List.<Object[]>of(new Object[]{ids.getFirst(), count});
        });
        when(settlement.progress(anyCollection())).thenAnswer(inv -> {
            Map<Long, DiscrepancySettlement.Progress> progress = new HashMap<>();
            ((Collection<Long>) inv.getArgument(0)).forEach(id -> progress.put(id, DiscrepancySettlement.Progress.NONE));
            return progress;
        });
        when(purchaseOrderReceiving.of(any())).thenReturn(new PurchaseOrderReceiving.Openness(false, false, null,
                List.of()));
        when(lots.findByGoodsReceiptNoteLineIdIn(anyList())).thenReturn(List.of());
        when(stockBalances.findByStoreIdAndProductIdIn(anyLong(), any())).thenReturn(List.of());
        when(tasks.findOpenInspections(anyList())).thenReturn(List.of());
        when(users.findAllById(any())).thenReturn(List.of());
        when(attachments.list(any(), anyLong())).thenReturn(List.of());
    }

    ReceivingLedger.Ledger standing(long orderId) {
        Map<Long, ReceivingLedger.Part> byPart = new LinkedHashMap<>();
        Map<Long, Integer> ordered = orderedByOrder.getOrDefault(orderId, Map.of());
        Map<Long, Integer> out = outstandingByOrder.getOrDefault(orderId, Map.of());
        Set<Long> replacementReceiptIds = replacements.stream()
                .map(DiscrepancyResolutionEvent::getGoodsReceiptNoteId)
                .filter(Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        Map<Long, Integer> confirmedCovered = new HashMap<>();
        allReceipts.values().stream()
                .filter(r -> Objects.equals(r.getPurchaseOrderId(), orderId)
                        && r.getStatus() == GoodsReceiptNoteStatus.CONFIRMED
                        && !replacementReceiptIds.contains(r.getId()))
                .forEach(r -> linesByReceipt.getOrDefault(r.getId(), List.of()).forEach(line ->
                        confirmedCovered.merge(line.getProductId(),
                                Math.max(line.getDocumentQty(), line.getDeliveredQty()), Integer::sum)));
        out.forEach((id, left) -> {
            int ord = ordered.getOrDefault(id, 0);
            int baseCovered = ord - left;
            int totalCovered = baseCovered + confirmedCovered.getOrDefault(id, 0);
            byPart.put(id, new ReceivingLedger.Part(ord, totalCovered, baseCovered, 0));
        });
        return new ReceivingLedger.Ledger(byPart, replacementReceiptIds);
    }
}
