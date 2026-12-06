package fu.hl.g64.motorflow.discrepancy.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus;
import fu.hl.g64.motorflow.catalog.repository.ProductOemCodeRepository;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.catalog.repository.ProductVehicleModelRepository;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.discrepancy.dto.DiscrepancyCaseResponse;
import fu.hl.g64.motorflow.discrepancy.dto.DiscrepancyHandlingRequest;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyCase;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyResolutionEvent;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DecisionStatus;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DecisionType;
import fu.hl.g64.motorflow.discrepancy.entity.enums.ResolutionType;
import fu.hl.g64.motorflow.discrepancy.helper.DiscrepancySettlement;
import fu.hl.g64.motorflow.discrepancy.helper.DiscrepancySettlement.Progress;
import fu.hl.g64.motorflow.discrepancy.helper.DiscrepancySettlement.Standing;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyCaseRepository;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyResolutionEventRepository;
import fu.hl.g64.motorflow.discrepancy.service.impl.DiscrepancyServiceImpl;
import fu.hl.g64.motorflow.inventory.dto.LotQuantity;
import fu.hl.g64.motorflow.inventory.dto.MovePosting;
import fu.hl.g64.motorflow.inventory.entity.Lot;
import fu.hl.g64.motorflow.inventory.entity.enums.LotSourceType;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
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
import fu.hl.g64.motorflow.receiving.entity.enums.ReceiptType;
import fu.hl.g64.motorflow.receiving.helper.ReceivingLedger;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteLineRepository;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteRepository;
import fu.hl.g64.motorflow.receiving.repository.PurchaseOrderRepository;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.enums.StoreStatus;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.CLOCK;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.product;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.store;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Legacy DiscrepancyServiceImpl.saveHandling test cases outside the Report 5.1 sheet.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DiscrepancySaveHandlingExtraUnitTest {

    private static final long PAD = 10, OIL = 11;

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

    private DiscrepancyServiceImpl service;
    private final AuthenticatedUser manager = auth(5, Role.BRANCH_MANAGER, 2L);
    private final AuthenticatedUser owner = auth(1, Role.OWNER, null);
    private GoodsReceiptNote grn;
    private DiscrepancyCase pad, oil;
    private final Map<Long, Progress> progress = new HashMap<>();
    private final List<Lot> grnLots = new ArrayList<>();

    @BeforeEach
    void data() {
        service = new DiscrepancyServiceImpl(discrepancies, events, receipts, receiptLines, orders, suppliers, stores,
                products, users, lots, posting, attachments, auditLog, ledger, settlement, oemCodes, vehicles,
                retailPrices, pricingPolicies, balances, notifications, CLOCK);
        grn = withId(GoodsReceiptNote.supplierDelivery(30, "PX-001", NOW.toLocalDate(), null, null,
                NOW.minusDays(1)), 40);
        PurchaseOrder order = withId(PurchaseOrder.create(3, 2, null, null, 1, NOW.minusDays(3)), 30);
        pad = withId(DiscrepancyCase.supplier(40, PAD, 2, 3, 1, 6, NOW.minusDays(1)), 50);
        oil = withId(DiscrepancyCase.supplier(40, OIL, 0, 0, 2, 2, NOW.minusDays(1)), 51);
        grnLots.add(withId(Lot.create(PAD, LotSourceType.RECEIPT, 1L, null, 3L, 2L, NOW.toLocalDate(), 60000, null,
                null, null), 900));
        grnLots.add(withId(Lot.create(OIL, LotSourceType.RECEIPT, 2L, null, 3L, 2L, NOW.toLocalDate(), 70000, null,
                null, null), 901));

        when(receipts.findById(40L)).thenAnswer(inv -> Optional.of(grn));
        when(receipts.findAllById(any())).thenAnswer(inv -> List.of(grn));
        when(orders.findById(30L)).thenReturn(Optional.of(order));
        when(orders.findAllById(any())).thenReturn(List.of(order));
        when(suppliers.findAllById(any())).thenReturn(List.of(withId(Supplier.create("NCC-03", "Minh Phát", null,
                null, null, null, NOW), 3)));
        when(stores.findAllById(any())).thenReturn(List.of(store(2, StoreStatus.ACTIVE, false)));
        when(products.findAllById(any())).thenReturn(List.of(product(PAD, "MA-PHANH-01", ProductStatus.ACTIVE),
                product(OIL, "NHOT-01", ProductStatus.ACTIVE)));
        when(discrepancies.findByReceiptForUpdate(40L)).thenAnswer(inv -> List.of(pad, oil));
        when(settlement.progress(anyCollection())).thenAnswer(inv -> {
            Map<Long, Progress> found = new HashMap<>();
            inv.<Collection<Long>>getArgument(0)
                    .forEach(id -> found.put(id, progress.getOrDefault(id, Progress.NONE)));
            return found;
        });
        when(settlement.standing(any())).thenAnswer(inv -> new Standing(inv.getArgument(0),
                progress.getOrDefault(((DiscrepancyCase) inv.getArgument(0)).getId(), Progress.NONE)));
        when(settlement.standings(anyCollection())).thenAnswer(inv -> {
            Map<Long, Standing> found = new HashMap<>();
            inv.<Collection<DiscrepancyCase>>getArgument(0)
                    .forEach(c -> found.put(c.getId(), new Standing(c, progress.getOrDefault(c.getId(), Progress.NONE))));
            return found;
        });
        when(receiptLines.findByGoodsReceiptNoteIdOrderByIdAsc(40L)).thenReturn(List.of(
                withId(GoodsReceiptNoteLine.expected(40, PAD, 60000L, 10), 1),
                withId(GoodsReceiptNoteLine.expected(40, OIL, 70000L, 5), 2)));
        when(lots.findByGoodsReceiptNoteLineIdIn(any())).thenAnswer(inv -> grnLots.stream()
                .filter(lot -> inv.<List<Long>>getArgument(0).contains(lot.getGoodsReceiptNoteLineId())).toList());
        long[] nextEvent = {700};
        when(events.save(any())).thenAnswer(inv -> withId(inv.getArgument(0, DiscrepancyResolutionEvent.class),
                nextEvent[0]++));
    }

    private static DiscrepancyHandlingRequest.Line line(long caseId, int returnQty, Integer replacementQty) {
        return new DiscrepancyHandlingRequest.Line(caseId, null, null, returnQty, replacementQty, null);
    }

    private static DiscrepancyCaseResponse row(List<DiscrepancyCaseResponse> rows, long caseId) {
        return rows.stream().filter(r -> r.id() == caseId).findFirst().orElseThrow();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private List<MovePosting> moves() {
        ArgumentCaptor<List> moved = ArgumentCaptor.forClass(List.class);
        verify(posting, atLeast(0)).moveAll(moved.capture());
        return moved.getAllValues().stream().flatMap(batch -> ((List<MovePosting>) batch).stream()).toList();
    }

    @Test
    @DisplayName("Extra B: unchanged handling saves nothing")
    void unchangedHandlingNoOp() {
        pad.decide(DecisionType.RETURN_AND_REPLACE, 5, NOW.minusDays(1));

        DiscrepancyCaseResponse found = row(service.saveHandling(manager, 40,
                new DiscrepancyHandlingRequest(List.of(line(50, 0, 2)), "NCC đồng ý")), 50);

        assertThat(found.returnRequiredQty()).isZero();
        assertThat(moves()).isEmpty();
        verify(auditLog, never()).save(any());
    }

    @Test
    @DisplayName("Extra A: GRN 40 is a transfer receipt -> MSG132")
    void transferReceiptNotFoundMsg132() {
        grn = withId(GoodsReceiptNote.transfer(ReceiptType.TRANSFER_IN, 80, NOW.minusDays(1)), 40);

        assertBusiness(() -> service.saveHandling(manager, 40,
                        new DiscrepancyHandlingRequest(List.of(line(50, 1, null)), "NCC đồng ý")),
                HttpStatus.NOT_FOUND, "MSG132");
    }

    @Test
    @DisplayName("Extra N: lowering agreed return releases 1 wrong pad back to WRONG_ITEM")
    void loweringAgreedReturnReleasesStock() {
        pad.agree(3, 0, 5);
        pad.decide(DecisionType.RETURN_AND_REPLACE, 1, NOW.minusDays(1));

        DiscrepancyCaseResponse found = row(service.saveHandling(manager, 40,
                new DiscrepancyHandlingRequest(List.of(line(50, 2, null)), "NCC đồng ý")), 50);

        assertThat(found.returnRequiredQty()).isEqualTo(2);
        assertThat(found.replacementRequiredQty()).isEqualTo(4);
        assertThat(moves()).singleElement().satisfies(m -> {
            assertThat(m.fromStatus()).isEqualTo(StockStatus.AWAITING_SUPPLIER_RETURN);
            assertThat(m.toStatus()).isEqualTo(StockStatus.WRONG_ITEM);
            assertThat(m.quantity()).isEqualTo(1);
            assertThat(m.lots()).containsExactly(new LotQuantity(900L, 1));
            assertThat(m.movementType()).isEqualTo(MovementType.RETURN_RELEASE);
        });
    }

    @Test
    @DisplayName("Extra B: blank note stored as null")
    void blankNoteSavedAsNull() {
        service.saveHandling(owner, 40, new DiscrepancyHandlingRequest(List.of(line(50, 0, 4)), "   "));

        ArgumentCaptor<AuditLog> saved = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLog).save(saved.capture());
        assertThat(saved.getValue().getReason()).isNull();
    }

    @Test
    @DisplayName("Extra A: missing lot for pad line throws IllegalStateException")
    void missingLotThrowsIllegalState() {
        grnLots.removeIf(lot -> lot.getProductId() == PAD);

        assertThatThrownBy(() -> service.saveHandling(manager, 40,
                new DiscrepancyHandlingRequest(List.of(line(50, 3, null)), "NCC đồng ý")))
                .isInstanceOf(IllegalStateException.class).hasMessage("no lot for part 10 on GRN 40");
        assertThat(moves()).isEmpty();
        verify(auditLog, never()).save(any());
        verify(settlement, times(0)).closeIfSettled(any(), anyLong(), any());
    }

    @Test
    @DisplayName("Extra N: Owner RETURN_NO_REPLACEMENT waives 2 short pads via CLOSED_BY_AGREEMENT")
    void ownerReturnNoReplacementWaivesShortage() {
        DiscrepancyCaseResponse found = row(service.saveHandling(owner, 40,
                new DiscrepancyHandlingRequest(List.of(new DiscrepancyHandlingRequest.Line(
                        50L, 3, 1, null, 0, DecisionType.RETURN_NO_REPLACEMENT)), "NCC đồng ý")), 50);

        assertThat(found.decisionStatus()).isEqualTo(DecisionStatus.DECIDED);
        ArgumentCaptor<DiscrepancyResolutionEvent> cap = ArgumentCaptor.forClass(DiscrepancyResolutionEvent.class);
        verify(events, atLeast(1)).save(cap.capture());
        assertThat(cap.getAllValues()).filteredOn(e -> e.getResolutionType() == ResolutionType.CLOSED_BY_AGREEMENT)
                .singleElement().satisfies(e -> assertThat(e.getQuantity()).isEqualTo(2));
    }

    @Test
    @DisplayName("Extra E: insufficient stock for hold propagates MSG84")
    void insufficientStockForHoldPropagatesMsg84() {
        when(posting.moveAll(any())).thenThrow(
                new BusinessException(HttpStatus.CONFLICT, "MSG84", "MA-PHANH-01", 3, 0));

        assertBusiness(() -> service.saveHandling(manager, 40,
                        new DiscrepancyHandlingRequest(List.of(line(50, 3, null)), "NCC đồng ý")),
                HttpStatus.CONFLICT, "MSG84");
    }
}
