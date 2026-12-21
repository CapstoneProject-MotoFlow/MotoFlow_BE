package fu.hl.g64.motorflow.transfer.unit;

import fu.hl.g64.motorflow.account.entity.enums.AccountStatus;
import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyCase;
import fu.hl.g64.motorflow.inventory.dto.StockAvailabilityResponse;
import fu.hl.g64.motorflow.store.entity.enums.StoreStatus;
import fu.hl.g64.motorflow.transfer.dto.TransferOrderCreateRequest;
import fu.hl.g64.motorflow.transfer.dto.TransferOrderDetailResponse;
import fu.hl.g64.motorflow.transfer.entity.ReplenishmentRequest;
import fu.hl.g64.motorflow.transfer.entity.ReplenishmentRequestLine;
import fu.hl.g64.motorflow.transfer.entity.TransferOrder;
import fu.hl.g64.motorflow.transfer.entity.TransferOrderLine;
import fu.hl.g64.motorflow.transfer.entity.enums.ReplenishmentRequestStatus;
import fu.hl.g64.motorflow.transfer.entity.enums.TransferOrderStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.account;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.store;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Report 5.1, sheet TransferOrder.create: TransferOrderServiceImpl.create(user, body), UTCID01-20.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class TransferOrderCreateUnitTest extends TransferOrderSheetUnitTestBase {

    private static final long ORDER_ID = 900L;

    private final List<TransferOrderLine> savedLines = new ArrayList<>();
    private ReplenishmentRequest request1;

    @BeforeEach
    void createData() {
        savedLines.clear();
        when(inventory.availability(any(), any())).thenReturn(List.of(
                new StockAvailabilityResponse(P1, "P1", 1, "Store 1", true, 10),
                new StockAvailabilityResponse(P2, "P2", 1, "Store 1", true, 4)));

        request1 = withId(ReplenishmentRequest.create(2L, null, 21L, NOW), 1L);
        when(requests.findByIdForUpdate(anyLong())).thenReturn(Optional.empty());
        when(requests.findByIdForUpdate(1L)).thenAnswer(inv -> Optional.of(request1));
        when(requestLines.findByReplenishmentRequestIdOrderById(1L))
                .thenReturn(List.of(ReplenishmentRequestLine.create(1L, P1, 6)));
        when(lines.plannedByProduct(anyLong())).thenReturn(List.of());

        DiscrepancyCase case1 = withId(DiscrepancyCase.transfer(7L, P1, 2, NOW), 1L);
        when(cases.findAllById(any())).thenReturn(List.of(case1));
        when(orders.findAllById(any())).thenReturn(List.of(withId(TransferOrder.create(null, 1L, 2L, 1L, NOW), 7L)));
        // X-02: the shared make-up figure, mocked as case 1's shortage 2 (no make-up lines on the case yet).
        lenient().when(reconciliation.separateMakeupOpen(anyLong(), any(), any())).thenReturn(Map.of(1L, 2));

        when(orders.save(any())).thenAnswer(inv -> withId(inv.<TransferOrder>getArgument(0), ORDER_ID));
        when(lines.saveAll(any())).thenAnswer(inv -> {
            savedLines.addAll(inv.<Collection<TransferOrderLine>>getArgument(0));
            return List.copyOf(savedLines);
        });
        when(lines.findByTransferOrderIdOrderByProductId(ORDER_ID)).thenAnswer(inv -> List.copyOf(savedLines));
        when(users.findByRoleAndStoreIdAndStatus(Role.BRANCH_MANAGER, 1L, AccountStatus.ACTIVE))
                .thenReturn(List.of(account(11L, Role.BRANCH_MANAGER, 1L)));
    }

    private static TransferOrderCreateRequest body(long source, long dest, Long requestId, long productId, int qty,
                                                   Long makeupForCaseId) {
        return new TransferOrderCreateRequest(requestId, source, dest,
                List.of(new TransferOrderCreateRequest.Line(productId, qty, makeupForCaseId)));
    }

    private static TransferOrderCreateRequest body(long source, long dest, Long requestId, long productId, int qty) {
        return body(source, dest, requestId, productId, qty, null);
    }

    private void assertCreated(TransferOrderDetailResponse result, long dest) {
        assertThat(result.status()).isEqualTo(TransferOrderStatus.AWAITING_DISPATCH);
        assertThat(result.sourceStoreId()).isEqualTo(1L);
        assertThat(result.destStoreId()).isEqualTo(dest);
        verify(auditLog).save(argThat(log -> "TRANSFER_ORDER_CREATED".equals(log.getAction())));
    }

    private void assertNothingSaved() {
        verify(orders, never()).save(any());
        verify(lines, never()).saveAll(any());
    }

    @Test
    @DisplayName("UTCID01 N: Owner, 1 -> 2, [{P1, 5}] -> AWAITING_DISPATCH, bm.kho notified TRANSFER_CREATED")
    void utcid01_ownerCreatesAndNotifiesSourceBm() {
        TransferOrderDetailResponse result = service.create(owner, body(1, 2, null, P1, 5));

        assertCreated(result, 2);
        assertThat(savedLines).singleElement().satisfies(line -> {
            assertThat(line.getProductId()).isEqualTo(P1);
            assertThat(line.getPlannedQty()).isEqualTo(5);
        });
        verify(notifications).notify(eq(11L), eq("TRANSFER_CREATED"), anyString(), eq("TRANSFER_ORDER"),
                eq(ORDER_ID));
    }

    @Test
    @DisplayName("UTCID02 N: bm.kho (11), 1 -> 2, rr=1, [{P1, 5}] -> request 1 IN_PROGRESS, bm.kho not notified")
    void utcid02_sourceBmCreatesForRequestWithoutSelfNotify() {
        TransferOrderDetailResponse result = service.create(bmKho, body(1, 2, 1L, P1, 5));

        assertCreated(result, 2);
        assertThat(result.replenishmentRequestId()).isEqualTo(1L);
        assertThat(request1.getStatus()).isEqualTo(ReplenishmentRequestStatus.IN_PROGRESS);
        verify(notifications, never()).notify(eq(11L), anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("UTCID03 B: bm.kho, rr=1, [{P1, 6}] = full remaining demand -> AWAITING_DISPATCH")
    void utcid03_exactRemainingDemandAccepted() {
        assertCreated(service.create(bmKho, body(1, 2, 1L, P1, 6)), 2);
        assertThat(request1.getStatus()).isEqualTo(ReplenishmentRequestStatus.IN_PROGRESS);
    }

    @Test
    @DisplayName("UTCID04 B: bm.kho, rr=1, [{P1, 7}] above remaining 6 -> 400 MSG202")
    void utcid04_aboveRemainingDemandRefused() {
        assertBusiness(() -> service.create(bmKho, body(1, 2, 1L, P1, 7)), HttpStatus.BAD_REQUEST, "MSG202");
        assertNothingSaved();
    }

    @Test
    @DisplayName("UTCID05 B: Owner, 1 -> 2, [{P1, 10}] = full sellable -> AWAITING_DISPATCH")
    void utcid05_exactSellableAccepted() {
        assertCreated(service.create(owner, body(1, 2, null, P1, 10)), 2);
    }

    @Test
    @DisplayName("UTCID06 B: Owner, 1 -> 2, [{P1, 11}] above sellable 10 -> 400 MSG201")
    void utcid06_aboveSellableRefused() {
        assertBusiness(() -> service.create(owner, body(1, 2, null, P1, 11)), HttpStatus.BAD_REQUEST, "MSG201");
        assertNothingSaved();
    }

    @Test
    @DisplayName("UTCID07 N: Owner sends to PLANNED store 4 -> AWAITING_DISPATCH")
    void utcid07_ownerSendsToPlannedStoreAllowed() {
        assertCreated(service.create(owner, body(1, 4, null, P1, 5)), 4);
    }

    @Test
    @DisplayName("UTCID08 A: bm.kho sends to PLANNED store 4 -> 400 MSG46")
    void utcid08_bmSendingToPlannedStoreRefused() {
        assertBusiness(() -> service.create(bmKho, body(1, 4, null, P1, 5)), HttpStatus.BAD_REQUEST, "MSG46");
        assertNothingSaved();
    }

    @Test
    @DisplayName("UTCID09 A: bm.cg (21) creates transfer -> 403 MSG05")
    void utcid09_branchStoreBmForbidden() {
        assertBusiness(() -> service.create(bmCg, body(1, 2, null, P1, 5)), HttpStatus.FORBIDDEN, "MSG05");
        assertNothingSaved();
    }

    @Test
    @DisplayName("UTCID10 A: source 1 -> dest 1 -> 400 MSG200")
    void utcid10_sameSourceAndDestRefused() {
        assertBusiness(() -> service.create(owner, body(1, 1, null, P1, 5)), HttpStatus.BAD_REQUEST, "MSG200");
        assertNothingSaved();
    }

    @Test
    @DisplayName("UTCID11 A: source 3 INACTIVE -> dest 2 -> 400 MSG46")
    void utcid11_inactiveSourceStoreRefused() {
        allStores.put(3L, store(3L, StoreStatus.INACTIVE, false));

        assertBusiness(() -> service.create(owner, body(3, 2, null, P1, 1)), HttpStatus.BAD_REQUEST, "MSG46");
        assertNothingSaved();
    }

    @Test
    @DisplayName("UTCID12 A: duplicate P1 in lines -> 400 MSG93")
    void utcid12_duplicatePartRefused() {
        TransferOrderCreateRequest req = new TransferOrderCreateRequest(null, 1L, 2L, List.of(
                new TransferOrderCreateRequest.Line(P1, 2, null),
                new TransferOrderCreateRequest.Line(P1, 3, null)));

        assertBusiness(() -> service.create(owner, req), HttpStatus.BAD_REQUEST, "MSG93");
        assertNothingSaved();
    }

    @Test
    @DisplayName("UTCID13 A: P3 DISCONTINUED -> 400 MSG94")
    void utcid13_discontinuedPartRefused() {
        assertBusiness(() -> service.create(owner, body(1, 2, null, P3, 1)), HttpStatus.BAD_REQUEST, "MSG94");
        assertNothingSaved();
    }

    @Test
    @DisplayName("UTCID14 A: unknown product 999 -> 404 MSG57")
    void utcid14_unknownPartNotFound() {
        assertBusiness(() -> service.create(owner, body(1, 2, null, 999L, 1)), HttpStatus.NOT_FOUND, "MSG57");
        assertNothingSaved();
    }

    @Test
    @DisplayName("UTCID15 A: unknown replenishment request 99999 -> 404 MSG95")
    void utcid15_unknownRequestNotFound() {
        assertBusiness(() -> service.create(owner, body(1, 2, 99999L, P1, 5)), HttpStatus.NOT_FOUND, "MSG95");
        assertNothingSaved();
    }

    @Test
    @DisplayName("UTCID16 A: replenishment request 1 CLOSED -> 409 MSG29")
    void utcid16_closedRequestRefused() {
        with(request1, "status", ReplenishmentRequestStatus.CLOSED);

        assertBusiness(() -> service.create(owner, body(1, 2, 1L, P1, 5)), HttpStatus.CONFLICT, "MSG29");
        assertNothingSaved();
    }

    @Test
    @DisplayName("UTCID17 A: request 1 of store 2 sent to store 3 (ACTIVE) -> 400 MSG203")
    void utcid17_destStoreMismatchWithRequestRefused() {
        assertBusiness(() -> service.create(owner, body(1, 3, 1L, P1, 5)), HttpStatus.BAD_REQUEST, "MSG203");
        assertNothingSaved();
    }

    @Test
    @DisplayName("UTCID18 A: request 1 has no P2 -> 400 MSG204")
    void utcid18_partMissingFromRequestRefused() {
        assertBusiness(() -> service.create(owner, body(1, 2, 1L, P2, 2)), HttpStatus.BAD_REQUEST, "MSG204");
        assertNothingSaved();
    }

    @Test
    @DisplayName("UTCID19 N: make-up line P1 x2 for open case 1 -> AWAITING_DISPATCH, makeupForCaseId=1")
    void utcid19_validMakeupLineCreated() {
        TransferOrderDetailResponse result = service.create(owner, body(1, 2, null, P1, 2, 1L));

        assertCreated(result, 2);
        assertThat(result.lines()).singleElement().satisfies(line -> assertThat(line.makeupForCaseId()).isEqualTo(1L));
    }

    @Test
    @DisplayName("UTCID20 A: make-up line P1 x3 exceeds shortage 2 of case 1 -> 400 MSG206")
    void utcid20_makeupExceedingShortageRefused() {
        assertBusiness(() -> service.create(owner, body(1, 2, null, P1, 3, 1L)), HttpStatus.BAD_REQUEST, "MSG206");
        assertNothingSaved();
    }
}
