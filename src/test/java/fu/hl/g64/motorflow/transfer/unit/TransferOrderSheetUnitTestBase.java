package fu.hl.g64.motorflow.transfer.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyCaseRepository;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyResolutionEventRepository;
import fu.hl.g64.motorflow.inventory.repository.StockBalanceRepository;
import fu.hl.g64.motorflow.inventory.service.InventoryPostingService;
import fu.hl.g64.motorflow.inventory.service.InventoryService;
import fu.hl.g64.motorflow.operation.repository.WarehouseTaskRepository;
import fu.hl.g64.motorflow.operation.service.AttachmentService;
import fu.hl.g64.motorflow.operation.service.NotificationService;
import fu.hl.g64.motorflow.operation.service.WarehouseTaskService;
import fu.hl.g64.motorflow.sales.helper.PickingGuide;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.Store;
import fu.hl.g64.motorflow.store.entity.enums.StoreStatus;
import fu.hl.g64.motorflow.store.helper.StoreScope;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import fu.hl.g64.motorflow.transfer.helper.RequestedParts;
import fu.hl.g64.motorflow.transfer.helper.TransferExcessAcceptance;
import fu.hl.g64.motorflow.transfer.helper.TransferReconciliation;
import fu.hl.g64.motorflow.transfer.repository.ReplenishmentRequestLineRepository;
import fu.hl.g64.motorflow.transfer.repository.ReplenishmentRequestRepository;
import fu.hl.g64.motorflow.transfer.repository.TransferOrderLineRepository;
import fu.hl.g64.motorflow.transfer.repository.TransferOrderRepository;
import fu.hl.g64.motorflow.transfer.service.ReplenishmentRequestService;
import fu.hl.g64.motorflow.transfer.service.impl.TransferOrderServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.CLOCK;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.product;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.store;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * Report 5.1 sheet base for TransferOrderServiceImpl (clock 2026-11-27 10:00).
 * Stores 1 (central), 2, 3 (ACTIVE), 4 (PLANNED); parts P1=1, P2=2 (ACTIVE), P3=3 (DISCONTINUED).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
abstract class TransferOrderSheetUnitTestBase {

    static final long P1 = 1L, P2 = 2L, P3 = 3L;

    @Mock TransferOrderRepository orders;
    @Mock TransferOrderLineRepository lines;
    @Mock ReplenishmentRequestRepository requests;
    @Mock ReplenishmentRequestLineRepository requestLines;
    @Mock DiscrepancyCaseRepository cases;
    @Mock DiscrepancyResolutionEventRepository events;
    @Mock StoreRepository stores;
    @Mock TransferReconciliation reconciliation;
    @Mock TransferExcessAcceptance excessAcceptance;
    @Mock ProductRepository products;
    @Mock InventoryService inventory;
    @Mock UserAccountRepository users;
    @Mock AuditLogRepository auditLog;
    @Mock NotificationService notifications;
    @Mock InventoryPostingService posting;
    @Mock WarehouseTaskRepository tasks;
    @Mock WarehouseTaskService warehouseTasks;
    @Mock PickingGuide guide;
    @Mock AttachmentService attachments;
    @Mock StockBalanceRepository balances;
    @Mock ReplenishmentRequestService replenishments;

    TransferOrderServiceImpl service;

    final AuthenticatedUser owner = auth(1L, Role.OWNER, null);
    final AuthenticatedUser bmKho = auth(11L, Role.BRANCH_MANAGER, 1L);
    final AuthenticatedUser bmCg = auth(21L, Role.BRANCH_MANAGER, 2L);
    final AuthenticatedUser bmHd = auth(31L, Role.BRANCH_MANAGER, 3L);
    final AuthenticatedUser nvKho1 = auth(12L, Role.STAFF, 1L);
    final AuthenticatedUser nvCg1 = auth(22L, Role.STAFF, 2L);

    final Map<Long, Store> allStores = new HashMap<>();
    final Map<Long, Product> allParts = new HashMap<>();
    final Map<Long, TransferReconciliation.Part> figures = new HashMap<>();

    @BeforeEach
    void baseData() {
        service = new TransferOrderServiceImpl(orders, lines, requests, requestLines, cases, stores,
                new StoreScope(stores), new RequestedParts(products), reconciliation, products, inventory, users,
                auditLog, notifications, posting, tasks, warehouseTasks, guide, attachments,
                balances, events, excessAcceptance, replenishments, CLOCK);

        allStores.clear();
        allStores.put(1L, store(1L, StoreStatus.ACTIVE, true));
        allStores.put(2L, store(2L, StoreStatus.ACTIVE, false));
        allStores.put(3L, store(3L, StoreStatus.ACTIVE, false));
        allStores.put(4L, store(4L, StoreStatus.PLANNED, false));

        allParts.clear();
        allParts.put(P1, product(P1, "P1", ProductStatus.ACTIVE));
        allParts.put(P2, product(P2, "P2", ProductStatus.ACTIVE));
        allParts.put(P3, product(P3, "P3", ProductStatus.DISCONTINUED));

        when(stores.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(allStores.get(inv.<Long>getArgument(0))));
        when(stores.findAllById(any())).thenAnswer(inv -> {
            List<Store> found = new ArrayList<>();
            inv.<Iterable<Long>>getArgument(0).forEach(id -> {
                if (allStores.containsKey(id)) {
                    found.add(allStores.get(id));
                }
            });
            return found;
        });
        when(stores.findByIsCentralTrue()).thenAnswer(inv -> Optional.ofNullable(allStores.get(1L)));

        when(products.findAllById(any())).thenAnswer(inv -> {
            List<Product> found = new ArrayList<>();
            inv.<Iterable<Long>>getArgument(0).forEach(id -> {
                if (allParts.containsKey(id) && !found.contains(allParts.get(id))) {
                    found.add(allParts.get(id));
                }
            });
            return found;
        });
        when(products.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(allParts.get(inv.<Long>getArgument(0))));

        figures.clear();
        TransferReconciliation.Part empty = new TransferReconciliation.Part(0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                TransferReconciliation.Rules.NONE);
        figures.put(P1, empty);
        figures.put(P2, empty);
        figures.put(P3, empty);
        when(users.findAllById(any())).thenReturn(List.of());
        when(reconciliation.byProduct(anyLong(), any())).thenReturn(figures);
        when(reconciliation.pendingClaims(anyLong())).thenReturn(Map.of());
        when(excessAcceptance.pending(anyLong())).thenReturn(List.of());
        when(excessAcceptance.check(any(), any())).thenReturn(null);
        // Review 05/12 (X-01): dispatch checks sellable stock through the guide; the fixtures hold plenty.
        lenient().when(guide.sellableByStore(any(), any())).thenAnswer(inv -> {
            Map<Long, ? extends Collection<Long>> asked = inv.getArgument(0);
            Map<Long, Map<Long, Integer>> stock = new HashMap<>();
            asked.forEach((store, ids) -> ids.forEach(id ->
                    stock.computeIfAbsent(store, key -> new HashMap<>()).put(id, 1000)));
            return stock;
        });
        when(orders.findDispatchedLots(anyLong())).thenReturn(List.of());
        when(orders.findReceipts(anyLong())).thenReturn(List.of());
        when(orders.findCases(anyLong())).thenReturn(List.of());
        when(orders.findEvents(any())).thenReturn(List.of());
        when(orders.findTransitLots(anyLong(), anyLong())).thenReturn(List.of());
        when(events.findPendingNoReplacementForUpdate(anyLong())).thenReturn(List.of());
        when(attachments.list(any(), anyLong())).thenReturn(List.of());
        when(auditLog.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    static TransferOrderLineRepository.ProductQty qty(long productId, long quantity) {
        return new TransferOrderLineRepository.ProductQty() {
            @Override public long getProductId() { return productId; }
            @Override public long getQty() { return quantity; }
        };
    }

    static TransferOrderRepository.TransitLotOfPart transitLot(long productId, long lotId, long quantity) {
        return new TransferOrderRepository.TransitLotOfPart() {
            @Override public long getProductId() { return productId; }
            @Override public long getLotId() { return lotId; }
            @Override public long getQuantity() { return quantity; }
        };
    }
}
