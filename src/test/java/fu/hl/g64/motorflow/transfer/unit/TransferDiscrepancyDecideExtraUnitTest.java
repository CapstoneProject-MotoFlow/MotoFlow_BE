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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.CLOCK;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.product;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.with;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Legacy TransferDiscrepancy.decide test cases retained outside Report 5.1 sheet mapping. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TransferDiscrepancyDecideExtraUnitTest {

    private static final long P1 = 101;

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
    private final AuthenticatedUser owner = auth(1, Role.OWNER, null);
    private final TransferOrderDetailResponse detail = mock(TransferOrderDetailResponse.class);

    @BeforeEach
    void defaultData() {
        service = new TransferDiscrepancyServiceImpl(orders, lines, reconciliation, cases, events, products, auditLog,
                notifications, transferOrders, mock(GoodsReceiptNoteLineRepository.class),
                mock(StockBalanceRepository.class), mock(InventoryPostingService.class), CLOCK);

        TransferOrder order = withId(TransferOrder.create(null, 1L, 2L, 1L, NOW), 1);
        order.dispatch(2L, null, null, NOW);
        with(order, "status", TransferOrderStatus.RECONCILING);
        when(orders.findByIdForUpdate(anyLong())).thenReturn(Optional.of(order));
        when(products.findById(P1)).thenReturn(Optional.of(product(P1, "P1", ProductStatus.ACTIVE)));
        DiscrepancyCase shortageP1 = withId(DiscrepancyCase.transfer(1L, P1, 2, NOW), 11);
        when(orders.findCases(1L)).thenReturn(List.of(shortageP1));
        when(cases.findByIdForUpdate(11L)).thenReturn(Optional.of(shortageP1));
        when(reconciliation.byProduct(eq(1L), any())).thenReturn(Map.of(P1,
                new TransferReconciliation.Part(5, 3, 0, 0, 0, 2, 0, 0, 0, 0,
                        new TransferReconciliation.Rules(0, 0, 0, 0, 0, 0, 1, 0, false))));
        // X-02: the shared make-up figure, mocked as this setup's open figure (no make-up lines on the case).
        lenient().when(reconciliation.decisionOpen(anyLong(), any(), any(), eq(false))).thenReturn(Map.of(11L, 1));
        when(events.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(transferOrders.detail(any(), eq(1L))).thenReturn(detail);
    }

    @Test
    @DisplayName("Extra B: no replacement for 1 after 1 is to come later")
    void noReplacementForRemainingOneAfterLateDeliveryOne() {
        TransferOrderDetailResponse result = service.decide(owner, 1,
                new TransferDecisionRequest(P1, Decision.NO_REPLACEMENT, 1, null, null));

        assertThat(result).isSameAs(detail);
        ArgumentCaptor<DiscrepancyResolutionEvent> saved = ArgumentCaptor.forClass(DiscrepancyResolutionEvent.class);
        verify(events).save(saved.capture());
        assertThat(saved.getValue().getResolutionType()).isEqualTo(ResolutionType.NO_REPLACEMENT);
        verify(auditLog).save(any());
        verify(notifications).notifyStoreManagers(eq(2L), eq("TRANSFER_DISCREPANCY_DECIDED"), anyString(),
                anyString(), eq(1L));
        verify(notifications).notifyStoreManagers(eq(1L), eq("TRANSFER_DISCREPANCY_DECIDED"), anyString(),
                anyString(), eq(1L));
    }
}
