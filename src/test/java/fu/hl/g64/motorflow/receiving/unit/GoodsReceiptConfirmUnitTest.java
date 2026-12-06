package fu.hl.g64.motorflow.receiving.unit;

import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyCase;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyResolutionEvent;
import fu.hl.g64.motorflow.discrepancy.entity.enums.ResolutionType;
import fu.hl.g64.motorflow.inventory.dto.NewLotPosting;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.receiving.dto.GoodsReceiptDetail;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNote;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNoteLine;
import fu.hl.g64.motorflow.receiving.entity.enums.GoodsReceiptNoteStatus;
import fu.hl.g64.motorflow.receiving.entity.enums.PurchaseOrderStatus;
import fu.hl.g64.motorflow.receiving.helper.PurchaseOrderReceiving;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Map;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Report 5.1, sheet GoodsReceipt.confirm: GoodsReceiptServiceImpl.confirm(manager, id), UTCID01-14.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class GoodsReceiptConfirmUnitTest extends GoodsReceiptSheetUnitTestBase {

    private GoodsReceiptNote grn1, grn2, grn3;
    private DiscrepancyCase case1;

    @BeforeEach
    void receiptsData() {
        grn1 = withId(GoodsReceiptNote.supplierDelivery(1L, "PX-001", NOW.toLocalDate(), null, null,
                NOW.minusHours(2)), 1L);
        grn1.submitResult(23L, null, null, NOW.minusHours(1));
        allReceipts.put(1L, grn1);
        linesByReceipt.put(1L, List.of(
                recorded(1L, 11L, P1, 60_000L, 10, 10, 0, 0),
                recorded(1L, 12L, P2, 25_000L, 5, 5, 0, 0)));

        grn2 = withId(GoodsReceiptNote.supplierDelivery(2L, "PX-002", NOW.toLocalDate(), null, null,
                NOW.minusHours(2)), 2L);
        grn2.submitResult(23L, null, null, NOW.minusHours(1));
        allReceipts.put(2L, grn2);
        linesByReceipt.put(2L, List.of(recorded(2L, 21L, P1, 60_000L, 4, 4, 0, 0)));

        grn3 = withId(GoodsReceiptNote.supplierDelivery(1L, "PX-003", NOW.toLocalDate(), null, null,
                NOW.minusHours(2)), 3L);
        grn3.submitResult(23L, null, null, NOW.minusHours(1));
        allReceipts.put(3L, grn3);
        linesByReceipt.put(3L, List.of(recorded(3L, 31L, P1, 60_000L, 2, 2, 0, 0)));

        case1 = withId(DiscrepancyCase.supplier(1L, P1, 2, 0, 0, 2, NOW.minusDays(1)), 1L);
        when(discrepancies.findAllByIdForUpdate(any())).thenReturn(List.of(case1));
        when(discrepancies.findAllById(any())).thenReturn(List.of(case1));

        when(posting.receiveNewLotsAll(anyList())).thenReturn(List.of());
    }

    private static GoodsReceiptNoteLine recorded(long receiptId, long lineId, long productId, long price,
                                                 int document, int delivered, int wrong, int damaged) {
        GoodsReceiptNoteLine line = withId(GoodsReceiptNoteLine.expected(receiptId, productId, price, document),
                lineId);
        line.record(document, delivered, wrong, damaged, null, null, null);
        return line;
    }

    private void assertRefused(AuthenticatedUser user, long id, HttpStatus status, String code) {
        assertBusiness(() -> service.confirm(user, id), status, code);
        verify(posting, never()).receiveNewLotsAll(anyList());
        verify(warehouseTasks, never()).confirmResult(any(), any(), anyLong());
    }

    @Test
    @DisplayName("UTCID01 N: Full delivery -> GRN 1 CONFIRMED, PO 1 FULLY_RECEIVED, 2 lots, receiving task cancelled")
    void utcid01_fullDeliveryConfirmsAndCompletesPo() {
        GoodsReceiptDetail detail = service.confirm(manager2, 1L);

        assertThat(detail.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        assertThat(po1.getStatus()).isEqualTo(PurchaseOrderStatus.FULLY_RECEIVED);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NewLotPosting>> cap = ArgumentCaptor.forClass(List.class);
        verify(posting).receiveNewLotsAll(cap.capture());
        assertThat(cap.getValue()).extracting(NewLotPosting::productId, NewLotPosting::purchaseUnitPrice,
                NewLotPosting::supplierId, l -> l.quantities().get(StockStatus.AVAILABLE))
                .containsExactly(tuple(P1, 60_000L, 1L, 10), tuple(P2, 25_000L, 1L, 5));
        assertThat(openedCases).isEmpty();
        verify(warehouseTasks).cancelForDocument(TaskType.SUPPLIER_RECEIVING, 1L);
    }

    @Test
    @DisplayName("UTCID02 N: P1 passed 7, wrong 1, damaged 2 -> lot statuses split, case opened, Owner notified")
    void utcid02_wrongAndDamagedOpenDiscrepancyCase() {
        linesByReceipt.put(1L, List.of(
                recorded(1L, 11L, P1, 60_000L, 10, 10, 1, 2),
                recorded(1L, 12L, P2, 25_000L, 5, 5, 0, 0)));

        GoodsReceiptDetail detail = service.confirm(manager2, 1L);

        assertThat(detail.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        assertThat(po1.getStatus()).isEqualTo(PurchaseOrderStatus.FULLY_RECEIVED);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NewLotPosting>> cap = ArgumentCaptor.forClass(List.class);
        verify(posting).receiveNewLotsAll(cap.capture());
        assertThat(cap.getValue().get(0).quantities()).containsExactlyInAnyOrderEntriesOf(Map.of(
                StockStatus.AVAILABLE, 7,
                StockStatus.WRONG_ITEM, 1,
                StockStatus.DAMAGED, 2));
        assertThat(openedCases).singleElement().satisfies(c -> {
            assertThat(c.getProductId()).isEqualTo(P1);
            assertThat(c.getWrongItemQty()).isEqualTo(1);
            assertThat(c.getDamagedQty()).isEqualTo(2);
            assertThat(c.getReplacementLimitQty()).isEqualTo(3);
        });
        verify(notifications).notifyOwners(eq("SUPPLIER_DISCREPANCY_OPENED"), anyString(), anyString(), eq(1L));
    }

    @Test
    @DisplayName("UTCID03 N: P1 doc 10 delivered 8 passed 8 -> case P1 short 2 replacement up to 2")
    void utcid03_shortDeliveryOpensShortageCase() {
        linesByReceipt.put(1L, List.of(
                recorded(1L, 11L, P1, 60_000L, 10, 8, 0, 0),
                recorded(1L, 12L, P2, 25_000L, 5, 5, 0, 0)));

        GoodsReceiptDetail detail = service.confirm(manager2, 1L);

        assertThat(detail.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        assertThat(po1.getStatus()).isEqualTo(PurchaseOrderStatus.FULLY_RECEIVED);
        assertThat(openedCases).singleElement().satisfies(c -> {
            assertThat(c.getProductId()).isEqualTo(P1);
            assertThat(c.getShortQty()).isEqualTo(2);
            assertThat(c.getReplacementLimitQty()).isEqualTo(2);
        });
    }

    @Test
    @DisplayName("UTCID04 N: P1 passed 12 -> 10 to stock, excess 2 awaiting Owner, Owner notified")
    void utcid04_excessMovesToAwaitingOwner() {
        linesByReceipt.put(1L, List.of(
                recorded(1L, 11L, P1, 60_000L, 10, 12, 0, 0),
                recorded(1L, 12L, P2, 25_000L, 5, 5, 0, 0)));

        GoodsReceiptDetail detail = service.confirm(manager2, 1L);

        assertThat(detail.lines().get(0).toStockQty()).isEqualTo(10);
        assertThat(detail.lines().get(0).excessQty()).isEqualTo(2);
        verify(notifications).notifyOwners(eq("EXCESS_AWAITING_DECISION"), anyString(), anyString(), eq(1L));
    }

    @Test
    @DisplayName("UTCID05 N: PO 2 (6/10 received) gets GRN 2 P1 x4 -> PO 2 FULLY_RECEIVED, RR 1 closed")
    void utcid05_poWithReplenishmentClosesRequestWhenFullyReceived() {
        GoodsReceiptDetail detail = service.confirm(manager2, 2L);

        assertThat(detail.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        assertThat(po2.getStatus()).isEqualTo(PurchaseOrderStatus.FULLY_RECEIVED);
        verify(replenishments).closeIfDone(manager2, 1L, "PURCHASE_ORDER_FULLY_RECEIVED");
    }

    @Test
    @DisplayName("UTCID06 B: PO 2 (6/10 received) gets GRN 2 P1 x5 -> lot P1 AVAILABLE 4, excess 1 awaiting Owner")
    void utcid06_remainingFourCapsStockAndOneBecomesExcess() {
        linesByReceipt.put(2L, List.of(recorded(2L, 21L, P1, 60_000L, 5, 5, 0, 0)));

        GoodsReceiptDetail detail = service.confirm(manager2, 2L);

        assertThat(po2.getStatus()).isEqualTo(PurchaseOrderStatus.FULLY_RECEIVED);
        assertThat(detail.lines().get(0).toStockQty()).isEqualTo(4);
        assertThat(detail.lines().get(0).excessQty()).isEqualTo(1);
        verify(notifications).notifyOwners(eq("EXCESS_AWAITING_DECISION"), anyString(), anyString(), eq(2L));
    }

    @Test
    @DisplayName("UTCID07 B: P1 delivered 10 damaged 10 -> Lot P1 DAMAGED 10 (no AVAILABLE), case damaged 10")
    void utcid07_allDamagedCreatesDamagedOnlyLot() {
        linesByReceipt.put(1L, List.of(
                recorded(1L, 11L, P1, 60_000L, 10, 10, 0, 10),
                recorded(1L, 12L, P2, 25_000L, 5, 5, 0, 0)));

        GoodsReceiptDetail detail = service.confirm(manager2, 1L);

        assertThat(detail.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NewLotPosting>> cap = ArgumentCaptor.forClass(List.class);
        verify(posting).receiveNewLotsAll(cap.capture());
        assertThat(cap.getValue().get(0).quantities()).containsExactlyEntriesOf(Map.of(StockStatus.DAMAGED, 10));
        assertThat(openedCases).singleElement().satisfies(c -> {
            assertThat(c.getDamagedQty()).isEqualTo(10);
            assertThat(c.getReplacementLimitQty()).isEqualTo(10);
        });
    }

    @Test
    @DisplayName("UTCID08 N: Replacement GRN 3 confirms 2 for case 1 (PO 1 P1 8/10) -> PO 1 status unchanged, case checked")
    void utcid08_replacementReceiptConfirmsEventAndKeepsPoStatus() {
        outstandingByOrder.get(1L).put(P1, 2);
        replacements.add(withId(DiscrepancyResolutionEvent.pending(1L, ResolutionType.REPLACEMENT_RECEIVED, 2, 3L,
                null, 23L, NOW.minusHours(2)), 900L));
        when(purchaseOrderReceiving.of(po1)).thenReturn(new PurchaseOrderReceiving.Openness(true, false, null,
                List.of()));

        GoodsReceiptDetail detail = service.confirm(manager2, 3L);

        assertThat(detail.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        assertThat(po1.getStatus()).isEqualTo(PurchaseOrderStatus.RECEIVING);
        assertThat(replacements.get(0).isConfirmed()).isTrue();
        assertThat(replacements.get(0).getQuantity()).isEqualTo(2);
        verify(settlement).closeIfSettled(eq(case1), eq(21L), any());
    }

    @Test
    @DisplayName("UTCID09 N: BM 21 confirms own recorded result -> confirmResult called by manager 21")
    void utcid09_bmSelfConfirmsInspectionTask() {
        with(grn1, "recordedBy", 21L);

        GoodsReceiptDetail detail = service.confirm(manager2, 1L);

        assertThat(detail.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        assertThat(po1.getStatus()).isEqualTo(PurchaseOrderStatus.FULLY_RECEIVED);
        verify(warehouseTasks).confirmResult(manager2, TaskType.INSPECTION, 1L);
    }

    @Test
    @DisplayName("UTCID10 A: GRN 1 status AWAITING_INSPECTION -> 409 MSG29, no lot created")
    void utcid10_awaitingInspectionRefused() {
        with(grn1, "status", GoodsReceiptNoteStatus.AWAITING_INSPECTION);

        assertRefused(manager2, 1L, HttpStatus.CONFLICT, "MSG29");
    }

    @Test
    @DisplayName("UTCID11 A: GRN 1 already CONFIRMED -> 409 MSG29, no second stock in")
    void utcid11_alreadyConfirmedRefused() {
        with(grn1, "status", GoodsReceiptNoteStatus.CONFIRMED);

        assertRefused(manager2, 1L, HttpStatus.CONFLICT, "MSG29");
    }

    @Test
    @DisplayName("UTCID12 A: BM 31 of store 3 confirms store 2 receipt -> 403 MSG05")
    void utcid12_otherStoreBmForbidden() {
        assertRefused(manager3, 1L, HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID13 A: Owner cannot confirm GRN -> 403 MSG05")
    void utcid13_ownerForbidden() {
        assertRefused(owner, 1L, HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID14 A: Unknown GRN 99999 -> 404 MSG132")
    void utcid14_unknownGrnNotFound() {
        assertRefused(manager2, 99999L, HttpStatus.NOT_FOUND, "MSG132");
    }
}
