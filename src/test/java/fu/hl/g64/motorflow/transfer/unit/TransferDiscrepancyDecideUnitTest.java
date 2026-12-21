package fu.hl.g64.motorflow.transfer.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyCase;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyResolutionEvent;
import fu.hl.g64.motorflow.discrepancy.entity.enums.ResolutionType;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyCaseRepository;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyResolutionEventRepository;
import fu.hl.g64.motorflow.inventory.repository.StockBalanceRepository;
import fu.hl.g64.motorflow.inventory.service.InventoryPostingService;
import fu.hl.g64.motorflow.operation.service.NotificationService;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteLineRepository;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.transfer.dto.TransferDecisionRequest;
import fu.hl.g64.motorflow.transfer.dto.TransferDecisionRequest.Decision;
import fu.hl.g64.motorflow.transfer.dto.TransferOrderDetailResponse;
import fu.hl.g64.motorflow.transfer.entity.TransferOrder;
import fu.hl.g64.motorflow.transfer.entity.enums.TransferOrderStatus;
import fu.hl.g64.motorflow.transfer.helper.TransferReconciliation;
import fu.hl.g64.motorflow.transfer.repository.TransferOrderLineRepository;
import fu.hl.g64.motorflow.transfer.repository.TransferOrderRepository;
import fu.hl.g64.motorflow.transfer.service.TransferOrderService;
import fu.hl.g64.motorflow.transfer.service.impl.TransferDiscrepancyServiceImpl;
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

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.CLOCK;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.product;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Report 5.1, sheet TransferDiscrepancy.decide: TransferDiscrepancyServiceImpl.decide(user, transferOrderId, body),
 * UTCID01-14.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@TestMethodOrder(MethodOrderer.MethodName.class)
class TransferDiscrepancyDecideUnitTest {

    private static final long P1 = 1L, P2 = 2L;

    @Mock TransferOrderRepository orders;
    @Mock TransferOrderLineRepository lines;
    @Mock TransferReconciliation reconciliation;
    @Mock DiscrepancyCaseRepository cases;
    @Mock DiscrepancyResolutionEventRepository events;
    @Mock ProductRepository products;
    @Mock AuditLogRepository auditLog;
    @Mock NotificationService notifications;
    @Mock TransferOrderService transferOrders;

    private TransferDiscrepancyServiceImpl service;

    private final AuthenticatedUser owner = auth(1L, Role.OWNER, null);
    private final AuthenticatedUser bmKho = auth(11L, Role.BRANCH_MANAGER, 1L);
    private final AuthenticatedUser bmCg = auth(21L, Role.BRANCH_MANAGER, 2L);
    private final AuthenticatedUser bmHd = auth(31L, Role.BRANCH_MANAGER, 3L);
    private final TransferOrderDetailResponse detail = mock(TransferOrderDetailResponse.class);

    private TransferOrder order;
    private DiscrepancyCase shortageP1;
    private int latePendingP1;

    @BeforeEach
    void defaultData() {
        service = new TransferDiscrepancyServiceImpl(orders, lines, reconciliation, cases, events, products, auditLog,
                notifications, transferOrders, mock(GoodsReceiptNoteLineRepository.class),
                mock(StockBalanceRepository.class), mock(InventoryPostingService.class), CLOCK);

        order = withId(TransferOrder.create(null, 1L, 2L, 1L, NOW.minusHours(5)), 1L);
        order.dispatch(11L, null, null, NOW.minusHours(4));
        with(order, "status", TransferOrderStatus.RECONCILING);

        when(orders.findByIdForUpdate(anyLong())).thenReturn(Optional.empty());
        when(orders.findByIdForUpdate(1L)).thenAnswer(inv -> Optional.of(order));

        when(products.findById(anyLong())).thenReturn(Optional.empty());
        when(products.findById(P1)).thenReturn(Optional.of(product(P1, "P1", ProductStatus.ACTIVE)));
        when(products.findById(P2)).thenReturn(Optional.of(product(P2, "P2", ProductStatus.ACTIVE)));

        shortageP1 = withId(DiscrepancyCase.transfer(1L, P1, 2, NOW.minusHours(1)), 11L);
        when(orders.findCases(1L)).thenAnswer(inv -> List.of(shortageP1));
        when(cases.findByIdForUpdate(11L)).thenReturn(Optional.of(shortageP1));

        latePendingP1 = 0;
        when(lines.openReceiptQty(1L)).thenReturn(List.of());
        when(reconciliation.byProduct(eq(1L), any())).thenAnswer(inv -> Map.of(P1,
                new TransferReconciliation.Part(5, 3, 0, 0, 0, 2, 0, 0, 0, 0,
                        new TransferReconciliation.Rules(0, 0, 0, 0, 0, 0, latePendingP1, 0, false))));
        when(events.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(transferOrders.detail(any(), eq(1L))).thenReturn(detail);
        // X-02: the shared make-up figure, mocked as this setup's open figure (no make-up lines on the case).
        lenient().when(reconciliation.decisionOpen(anyLong(), any(), any(), anyBoolean())).thenAnswer(inv -> {
            boolean late = inv.getArgument(3);
            long expected = late ? 0 : lines.openReceiptQty(1L).stream().filter(row -> row.getProductId() == P1)
                    .mapToLong(row -> row.getQty()).sum();
            return Map.of(shortageP1.getId(), Math.max(2 - (int) Math.max(latePendingP1, expected), 0));
        });
    }

    private static TransferDecisionRequest body(long productId, Decision decision, int quantity, String reason) {
        return new TransferDecisionRequest(productId, decision, quantity, null, reason);
    }

    private DiscrepancyResolutionEvent savedEvent() {
        ArgumentCaptor<DiscrepancyResolutionEvent> saved = ArgumentCaptor.forClass(DiscrepancyResolutionEvent.class);
        verify(events).save(saved.capture());
        return saved.getValue();
    }

    private void assertDecided(TransferOrderDetailResponse result) {
        assertThat(result).isSameAs(detail);
        verify(auditLog).save(any());
        verify(notifications).notifyStoreManagers(eq(2L), eq("TRANSFER_DISCREPANCY_DECIDED"), anyString(),
                anyString(), eq(1L));
        verify(notifications).notifyStoreManagers(eq(1L), eq("TRANSFER_DISCREPANCY_DECIDED"), anyString(),
                anyString(), eq(1L));
    }

    private void assertNothingDecided() {
        verify(events, never()).save(any());
        verify(auditLog, never()).save(any());
        verify(notifications, never()).notifyStoreManagers(anyLong(), anyString(), anyString(), anyString(),
                anyLong());
    }

    @Test
    @DisplayName("UTCID01 N: bm.cg (21) decides LATE_DELIVERY 2 -> saved, both BMs & Owner notified")
    void utcid01_destBmDecidesLateDeliveryNotifiesOwners() {
        assertDecided(service.decide(bmCg, 1L, body(P1, Decision.LATE_DELIVERY, 2, null)));

        DiscrepancyResolutionEvent saved = savedEvent();
        assertThat(saved.getDiscrepancyCaseId()).isEqualTo(11L);
        assertThat(saved.getResolutionType()).isEqualTo(ResolutionType.LATE_DELIVERY_RECEIVED);
        assertThat(saved.getQuantity()).isEqualTo(2);
        assertThat(saved.getConfirmedAt()).isNull();
        verify(notifications).notifyOwners(eq("TRANSFER_DISCREPANCY_DECIDED"), anyString(), anyString(), eq(1L));
    }

    @Test
    @DisplayName("UTCID02 N: Owner decides NO_REPLACEMENT 2 with reason -> saved, Owner not notified")
    void utcid02_ownerDecidesNoReplacementWithoutSelfNotify() {
        assertDecided(service.decide(owner, 1L, body(P1, Decision.NO_REPLACEMENT, 2, "Kho tổng hết hàng")));

        DiscrepancyResolutionEvent saved = savedEvent();
        assertThat(saved.getResolutionType()).isEqualTo(ResolutionType.NO_REPLACEMENT);
        assertThat(saved.getQuantity()).isEqualTo(2);
        assertThat(saved.getReason()).isEqualTo("Kho tổng hết hàng");
        verify(notifications, never()).notifyOwners(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("UTCID03 N: bm.cg decides LATE_DELIVERY 1 of 2 -> 1 left undecided")
    void utcid03_partialLateDeliveryAllowed() {
        assertDecided(service.decide(bmCg, 1L, body(P1, Decision.LATE_DELIVERY, 1, null)));

        assertThat(savedEvent().getQuantity()).isEqualTo(1);
    }

    @Test
    @DisplayName("UTCID04 B: quantity 3 above undecided shortage 2 -> 400 MSG217")
    void utcid04_aboveShortageRefused() {
        assertBusiness(() -> service.decide(bmCg, 1L, body(P1, Decision.LATE_DELIVERY, 3, null)),
                HttpStatus.BAD_REQUEST, "MSG217");
        assertNothingDecided();
    }

    @Test
    @DisplayName("UTCID05 B: late delivery 2 already pending -> NO_REPLACEMENT 1 refused 400 MSG217")
    void utcid05_alreadyLateDeliveryPendingRefused() {
        latePendingP1 = 2;

        assertBusiness(() -> service.decide(bmCg, 1L, body(P1, Decision.NO_REPLACEMENT, 1, null)),
                HttpStatus.BAD_REQUEST, "MSG217");
        assertNothingDecided();
    }

    @Test
    @DisplayName("UTCID06 A: open receipt GRN-T2 already open for P1 x2 -> NO_REPLACEMENT 1 refused 400 MSG217")
    void utcid06_openReceiptCoversShortageRefused() {
        when(lines.openReceiptQty(1L)).thenReturn(List.of(TransferOrderSheetUnitTestBase.qty(P1, 2L)));

        assertBusiness(() -> service.decide(bmCg, 1L, body(P1, Decision.NO_REPLACEMENT, 1, null)),
                HttpStatus.BAD_REQUEST, "MSG217");
        assertNothingDecided();
    }

    @Test
    @DisplayName("UTCID07 A: RETURN_TO_SOURCE refused 400 MSG345")
    void utcid07_returnToSourceRefused() {
        assertBusiness(() -> service.decide(bmCg, 1L, body(P1, Decision.RETURN_TO_SOURCE, 2, null)),
                HttpStatus.BAD_REQUEST, "MSG345");
        assertNothingDecided();
    }

    @Test
    @DisplayName("UTCID08 A: LOSS refused 400 MSG345")
    void utcid08_lossRefused() {
        assertBusiness(() -> service.decide(owner, 1L, body(P1, Decision.LOSS, 2, null)),
                HttpStatus.BAD_REQUEST, "MSG345");
        assertNothingDecided();
    }

    @Test
    @DisplayName("UTCID09 A: order still IN_TRANSIT -> 409 MSG29")
    void utcid09_inTransitOrderRefused() {
        with(order, "status", TransferOrderStatus.IN_TRANSIT);

        assertBusiness(() -> service.decide(bmCg, 1L, body(P1, Decision.LATE_DELIVERY, 2, null)),
                HttpStatus.CONFLICT, "MSG29");
        assertNothingDecided();
    }

    @Test
    @DisplayName("UTCID10 A: bm.kho (source store 1) -> 403 MSG05")
    void utcid10_sourceBmForbidden() {
        assertBusiness(() -> service.decide(bmKho, 1L, body(P1, Decision.LATE_DELIVERY, 2, null)),
                HttpStatus.FORBIDDEN, "MSG05");
        assertNothingDecided();
    }

    @Test
    @DisplayName("UTCID11 A: bm.hd (other store 3) -> 403 MSG05")
    void utcid11_otherStoreBmForbidden() {
        assertBusiness(() -> service.decide(bmHd, 1L, body(P1, Decision.LATE_DELIVERY, 2, null)),
                HttpStatus.FORBIDDEN, "MSG05");
        assertNothingDecided();
    }

    @Test
    @DisplayName("UTCID12 A: order 99999 not found -> 404 MSG175")
    void utcid12_unknownOrderNotFound() {
        assertBusiness(() -> service.decide(bmCg, 99999L, body(P1, Decision.LATE_DELIVERY, 2, null)),
                HttpStatus.NOT_FOUND, "MSG175");
        assertNothingDecided();
    }

    @Test
    @DisplayName("UTCID13 A: product 999 not found -> 404 MSG57")
    void utcid13_unknownProductNotFound() {
        assertBusiness(() -> service.decide(bmCg, 1L, body(999L, Decision.LATE_DELIVERY, 2, null)),
                HttpStatus.NOT_FOUND, "MSG57");
        assertNothingDecided();
    }

    @Test
    @DisplayName("UTCID14 A: P2 has no open discrepancy case -> 400 MSG216")
    void utcid14_partWithoutCaseRefused() {
        assertBusiness(() -> service.decide(bmCg, 1L, body(P2, Decision.LATE_DELIVERY, 1, null)),
                HttpStatus.BAD_REQUEST, "MSG216");
        assertNothingDecided();
    }
}
