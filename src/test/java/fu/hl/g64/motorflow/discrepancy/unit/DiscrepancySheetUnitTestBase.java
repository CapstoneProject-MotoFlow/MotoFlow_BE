package fu.hl.g64.motorflow.discrepancy.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus;
import fu.hl.g64.motorflow.catalog.repository.ProductOemCodeRepository;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.catalog.repository.ProductVehicleModelRepository;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyCase;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyResolutionEvent;
import fu.hl.g64.motorflow.discrepancy.helper.DiscrepancySettlement;
import fu.hl.g64.motorflow.discrepancy.helper.DiscrepancySettlement.Progress;
import fu.hl.g64.motorflow.discrepancy.helper.DiscrepancySettlement.Standing;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyCaseRepository;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyResolutionEventRepository;
import fu.hl.g64.motorflow.discrepancy.service.impl.DiscrepancyServiceImpl;
import fu.hl.g64.motorflow.inventory.entity.Lot;
import fu.hl.g64.motorflow.inventory.entity.enums.LotSourceType;
import fu.hl.g64.motorflow.inventory.repository.LotRepository;
import fu.hl.g64.motorflow.inventory.repository.StockBalanceRepository;
import fu.hl.g64.motorflow.inventory.service.InventoryPostingService;
import fu.hl.g64.motorflow.operation.service.AttachmentService;
import fu.hl.g64.motorflow.operation.service.NotificationService;
import fu.hl.g64.motorflow.partner.entity.Supplier;
import fu.hl.g64.motorflow.partner.repository.SupplierRepository;
import fu.hl.g64.motorflow.pricing.repository.PricingPolicyRepository;
import fu.hl.g64.motorflow.pricing.service.RetailPriceService;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNote;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNoteLine;
import fu.hl.g64.motorflow.receiving.entity.PurchaseOrder;
import fu.hl.g64.motorflow.receiving.helper.ReceivingLedger;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteLineRepository;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteRepository;
import fu.hl.g64.motorflow.receiving.repository.PurchaseOrderRepository;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.enums.StoreStatus;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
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
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.product;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.store;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/**
 * Report 5.1 sheet base for DiscrepancyServiceImpl (clock 2026-11-27 10:00).
 * PO 1 (supplier 1, store 2), receipt 1 (GRN-1, CONFIRMED) with line 11 (P1) and line 12 (P2); lot 6 holds P1.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
abstract class DiscrepancySheetUnitTestBase {

    static final long P1 = 1, P2 = 2;

    @Mock DiscrepancyCaseRepository discrepancies;
    @Mock DiscrepancyResolutionEventRepository events;
    @Mock GoodsReceiptNoteRepository receipts;
    @Mock GoodsReceiptNoteLineRepository receiptLines;
    @Mock PurchaseOrderRepository orders;
    @Mock SupplierRepository suppliers;
    @Mock StoreRepository stores;
    @Mock ProductRepository products;
    @Mock UserAccountRepository users;
    @Mock LotRepository lots;
    @Mock InventoryPostingService posting;
    @Mock AttachmentService attachments;
    @Mock AuditLogRepository auditLog;
    @Mock ReceivingLedger ledger;
    @Mock DiscrepancySettlement settlement;
    @Mock ProductOemCodeRepository oemCodes;
    @Mock ProductVehicleModelRepository vehicles;
    @Mock RetailPriceService retailPrices;
    @Mock PricingPolicyRepository pricingPolicies;
    @Mock StockBalanceRepository balances;
    @Mock NotificationService notifications;

    DiscrepancyServiceImpl service;
    final AuthenticatedUser owner = auth(1, Role.OWNER, null);
    final AuthenticatedUser manager2 = auth(21, Role.BRANCH_MANAGER, 2L);
    final AuthenticatedUser manager3 = auth(31, Role.BRANCH_MANAGER, 3L);

    GoodsReceiptNote grn1;
    PurchaseOrder po1;
    DiscrepancyCase case1, case2;
    final Map<Long, DiscrepancyCase> caseMap = new HashMap<>();
    final Map<Long, Progress> progress = new HashMap<>();
    final List<Lot> grnLots = new ArrayList<>();
    final List<DiscrepancyResolutionEvent> savedEvents = new ArrayList<>();
    final List<AuditLog> savedLogs = new ArrayList<>();
    long nextEvent = 700, nextLog = 1;

    @BeforeEach
    void baseData() {
        service = new DiscrepancyServiceImpl(discrepancies, events, receipts, receiptLines, orders, suppliers, stores,
                products, users, lots, posting, attachments, auditLog, ledger, settlement, oemCodes, vehicles,
                retailPrices, pricingPolicies, balances, notifications, CLOCK);

        grn1 = withId(GoodsReceiptNote.supplierDelivery(1L, "PX-001", NOW.toLocalDate(), null, null,
                NOW.minusDays(1)), 1L);
        grn1.submitResult(23L, null, null, NOW.minusHours(2));
        grn1.confirm(21L, NOW.minusHours(1));
        po1 = withId(PurchaseOrder.create(1L, 2L, null, null, 1L, NOW.minusDays(3)), 1L);

        case1 = withId(DiscrepancyCase.supplier(1L, P1, 0, 1, 2, 3, NOW.minusHours(1)), 1L);
        case2 = withId(DiscrepancyCase.supplier(1L, P2, 2, 0, 0, 2, NOW.minusHours(1)), 2L);
        caseMap.put(1L, case1);
        caseMap.put(2L, case2);

        grnLots.add(withId(Lot.create(P1, LotSourceType.RECEIPT, 11L, null, 1L, 2L, NOW.toLocalDate(), 60_000L, null,
                null, null), 6L));
        grnLots.add(withId(Lot.create(P2, LotSourceType.RECEIPT, 12L, null, 1L, 2L, NOW.toLocalDate(), 25_000L, null,
                null, null), 7L));

        when(receipts.findById(1L)).thenAnswer(inv -> Optional.ofNullable(grn1));
        when(receipts.findAllById(any())).thenAnswer(inv -> grn1 == null ? List.of() : List.of(grn1));
        when(orders.findById(1L)).thenReturn(Optional.of(po1));
        when(orders.findAllById(any())).thenReturn(List.of(po1));
        when(suppliers.findAllById(any())).thenReturn(List.of(withId(Supplier.create("NCC-01", "Minh Phat", null,
                null, null, null, NOW), 1L)));
        when(stores.findAllById(any())).thenReturn(List.of(store(2, StoreStatus.ACTIVE, false)));
        when(products.findAllById(any())).thenReturn(List.of(
                product(P1, "P1", ProductStatus.ACTIVE),
                product(P2, "P2", ProductStatus.ACTIVE)));

        when(discrepancies.findByReceiptForUpdate(1L)).thenAnswer(inv -> List.of(case1, case2));
        when(discrepancies.findReceiptIdOf(anyLong())).thenAnswer(inv -> {
            DiscrepancyCase c = caseMap.get(inv.<Long>getArgument(0));
            return c == null ? Optional.empty() : Optional.of(c.getGoodsReceiptNoteId());
        });
        when(discrepancies.findAllByIdForUpdate(any())).thenAnswer(inv -> {
            List<DiscrepancyCase> found = new ArrayList<>();
            inv.<Iterable<Long>>getArgument(0).forEach(id -> {
                if (caseMap.containsKey(id)) {
                    found.add(caseMap.get(id));
                }
            });
            return found;
        });

        when(settlement.progress(anyCollection())).thenAnswer(inv -> {
            Map<Long, Progress> found = new HashMap<>();
            inv.<Collection<Long>>getArgument(0)
                    .forEach(id -> found.put(id, progress.getOrDefault(id, Progress.NONE)));
            return found;
        });
        when(settlement.standing(any())).thenAnswer(inv -> standingOf(inv.getArgument(0)));
        when(settlement.standings(anyCollection())).thenAnswer(inv -> {
            Map<Long, Standing> found = new HashMap<>();
            inv.<Collection<DiscrepancyCase>>getArgument(0)
                    .forEach(c -> found.put(c.getId(), standingOf(c)));
            return found;
        });

        when(receiptLines.findByGoodsReceiptNoteIdOrderByIdAsc(1L)).thenReturn(List.of(
                withId(GoodsReceiptNoteLine.expected(1L, P1, 60_000L, 10), 11L),
                withId(GoodsReceiptNoteLine.expected(1L, P2, 25_000L, 5), 12L)));
        when(lots.findByGoodsReceiptNoteLineIdIn(any())).thenAnswer(inv -> grnLots.stream()
                .filter(lot -> inv.<List<Long>>getArgument(0).contains(lot.getGoodsReceiptNoteLineId())).toList());
        when(events.save(any())).thenAnswer(inv -> {
            DiscrepancyResolutionEvent e = withId(inv.getArgument(0, DiscrepancyResolutionEvent.class), nextEvent++);
            savedEvents.add(e);
            return e;
        });
        when(auditLog.save(any())).thenAnswer(inv -> {
            AuditLog step = withId(inv.getArgument(0, AuditLog.class), nextLog++);
            savedLogs.add(step);
            return step;
        });
    }

    Standing standingOf(DiscrepancyCase found) {
        return new Standing(found, progress.getOrDefault(found.getId(), Progress.NONE));
    }
}
