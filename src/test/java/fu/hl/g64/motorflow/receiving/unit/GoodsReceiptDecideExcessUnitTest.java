package fu.hl.g64.motorflow.receiving.unit;

import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyCase;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DecisionStatus;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DecisionType;
import fu.hl.g64.motorflow.inventory.dto.LotReceiptPosting;
import fu.hl.g64.motorflow.inventory.dto.NewLotPosting;
import fu.hl.g64.motorflow.inventory.entity.Lot;
import fu.hl.g64.motorflow.inventory.entity.enums.LotSourceType;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.receiving.dto.ExcessDecisionRequest;
import fu.hl.g64.motorflow.receiving.dto.ExcessDecisionRequest.Choice;
import fu.hl.g64.motorflow.receiving.dto.GoodsReceiptDetail;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNote;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNoteLine;
import fu.hl.g64.motorflow.receiving.entity.enums.ExcessDecision;
import fu.hl.g64.motorflow.receiving.entity.enums.GoodsReceiptNoteStatus;
import fu.hl.g64.motorflow.receiving.entity.enums.PurchaseOrderStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Report 5.1, sheet GoodsReceipt.decideExcess: GoodsReceiptServiceImpl.decideExcess(owner, id, request), UTCID01-10.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class GoodsReceiptDecideExcessUnitTest extends GoodsReceiptSheetUnitTestBase {

    private GoodsReceiptNote grn1;
    private GoodsReceiptNoteLine line11, line12;
    private Lot lot6;
    private final List<DiscrepancyCase> existingCases = new ArrayList<>();
    private final List<Lot> existingLots = new ArrayList<>();

    @BeforeEach
    void excessData() {
        grn1 = withId(GoodsReceiptNote.supplierDelivery(1L, "PX-001", NOW.toLocalDate(), null, null,
                NOW.minusHours(2)), 1L);
        grn1.submitResult(23L, null, null, NOW.minusHours(1));
        grn1.confirm(21L, NOW.minusMinutes(30));

        line11 = withId(GoodsReceiptNoteLine.expected(1L, P1, 60_000L, 10), 11L);
        line11.record(10, 12, 0, 0, null, null, null);
        line11.settleExcess(2);

        line12 = withId(GoodsReceiptNoteLine.expected(1L, P2, 25_000L, 5), 12L);
        line12.record(5, 5, 0, 0, null, null, null);
        line12.settleExcess(0);

        allReceipts.put(1L, grn1);
        linesByReceipt.put(1L, List.of(line11, line12));

        lot6 = withId(Lot.create(P1, LotSourceType.RECEIPT, 11L, null, 1L, 2L, NOW.toLocalDate(), 60_000L,
                null, null, null), 6L);
        existingLots.add(lot6);

        when(discrepancies.findByReceiptForUpdate(1L)).thenAnswer(inv -> List.copyOf(existingCases));
        when(lots.findByGoodsReceiptNoteLineIdIn(anyList())).thenAnswer(inv -> existingLots.stream()
                .filter(l -> inv.<List<Long>>getArgument(0).contains(l.getGoodsReceiptNoteLineId())).toList());
    }

    private static ExcessDecisionRequest req(ExcessDecisionRequest.Line... lines) {
        return new ExcessDecisionRequest(List.of(lines));
    }

    private static ExcessDecisionRequest.Line line(long lineId, Choice choice) {
        return new ExcessDecisionRequest.Line(lineId, choice);
    }

    @Test
    @DisplayName("UTCID01 N: Owner accepts excess 2 on line 11 -> lot 6 +2 AVAILABLE, BM store 2 notified")
    void utcid01_acceptExcessIntoExistingLot() {
        GoodsReceiptDetail detail = service.decideExcess(owner, 1L, req(line(11L, Choice.ACCEPTED)));

        assertThat(detail.lines().get(0).excessDecision()).isEqualTo(ExcessDecision.ACCEPTED);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LotReceiptPosting>> cap = ArgumentCaptor.forClass(List.class);
        verify(posting).receiveIntoLotsAll(cap.capture());
        assertThat(cap.getValue()).singleElement().satisfies(p -> {
            assertThat(p.lotId()).isEqualTo(6L);
            assertThat(p.quantities()).containsExactlyEntriesOf(Map.of(StockStatus.AVAILABLE, 2));
            assertThat(p.movementType()).isEqualTo(MovementType.EXCESS_ACCEPTED);
        });
        verify(notifications).notifyStoreManagers(eq(2L), eq("EXCESS_DECIDED"), anyString(), anyString(), eq(1L));
    }

    @Test
    @DisplayName("UTCID02 N: Owner rejects excess 2 on line 11 -> lot 6 +2 AWAITING_SUPPLIER_RETURN, new case RETURN_NO_REPLACEMENT")
    void utcid02_rejectExcessCreatesReturnOnlyCase() {
        GoodsReceiptDetail detail = service.decideExcess(owner, 1L, req(line(11L, Choice.REJECTED)));

        assertThat(detail.lines().get(0).excessDecision()).isEqualTo(ExcessDecision.REJECTED);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LotReceiptPosting>> cap = ArgumentCaptor.forClass(List.class);
        verify(posting).receiveIntoLotsAll(cap.capture());
        assertThat(cap.getValue()).singleElement().satisfies(p -> {
            assertThat(p.lotId()).isEqualTo(6L);
            assertThat(p.quantities()).containsExactlyEntriesOf(Map.of(StockStatus.AWAITING_SUPPLIER_RETURN, 2));
            assertThat(p.movementType()).isEqualTo(MovementType.EXCESS_REJECTED);
        });
        assertThat(openedCases).singleElement().satisfies(c -> {
            assertThat(c.getProductId()).isEqualTo(P1);
            assertThat(c.getRejectedExcessQty()).isEqualTo(2);
            assertThat(c.getDecisionType()).isEqualTo(DecisionType.RETURN_NO_REPLACEMENT);
            assertThat(c.getDecisionStatus()).isEqualTo(DecisionStatus.DECIDED);
        });
    }

    @Test
    @DisplayName("UTCID03 N: Existing undecided case 1 (damaged 1) + reject excess 2 -> case gets 2, stays UNDECIDED")
    void utcid03_rejectExcessJoinsUndecidedCaseAndKeepsUndecided() {
        DiscrepancyCase case1 = withId(DiscrepancyCase.supplier(1L, P1, 0, 0, 1, 1, NOW.minusHours(1)), 1L);
        existingCases.add(case1);

        GoodsReceiptDetail detail = service.decideExcess(owner, 1L, req(line(11L, Choice.REJECTED)));

        assertThat(detail.lines().get(0).excessDecision()).isEqualTo(ExcessDecision.REJECTED);
        assertThat(case1.getRejectedExcessQty()).isEqualTo(2);
        assertThat(case1.getDecisionStatus()).isEqualTo(DecisionStatus.UNDECIDED);
    }

    @Test
    @DisplayName("UTCID04 N: Line 11 all excess 3 without existing lot -> receiveNewLotsAll AVAILABLE 3 cost 60,000")
    void utcid04_acceptAllExcessWithoutLotCreatesNewLot() {
        with(po1, "status", PurchaseOrderStatus.FULLY_RECEIVED);
        line11.record(0, 3, 0, 0, null, null, null);
        line11.settleExcess(3);
        existingLots.clear();

        GoodsReceiptDetail detail = service.decideExcess(owner, 1L, req(line(11L, Choice.ACCEPTED)));

        assertThat(detail.lines().get(0).excessDecision()).isEqualTo(ExcessDecision.ACCEPTED);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NewLotPosting>> cap = ArgumentCaptor.forClass(List.class);
        verify(posting).receiveNewLotsAll(cap.capture());
        assertThat(cap.getValue()).singleElement().satisfies(p -> {
            assertThat(p.productId()).isEqualTo(P1);
            assertThat(p.purchaseUnitPrice()).isEqualTo(60_000L);
            assertThat(p.supplierId()).isEqualTo(1L);
            assertThat(p.quantities()).containsExactlyEntriesOf(Map.of(StockStatus.AVAILABLE, 3));
        });
    }

    @Test
    @DisplayName("UTCID05 N: Line 11 ACCEPTED (lot 6) + line 12 REJECTED (no lot) -> P1 +2 AVAILABLE, P2 +1 AWAITING_SUPPLIER_RETURN")
    void utcid05_mixedLotAndNoLotExcessDecisions() {
        line12.record(0, 1, 0, 0, null, null, null);
        line12.settleExcess(1);

        GoodsReceiptDetail detail = service.decideExcess(owner, 1L,
                req(line(11L, Choice.ACCEPTED), line(12L, Choice.REJECTED)));

        assertThat(detail.lines().get(0).excessDecision()).isEqualTo(ExcessDecision.ACCEPTED);
        assertThat(detail.lines().get(1).excessDecision()).isEqualTo(ExcessDecision.REJECTED);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LotReceiptPosting>> intoLots = ArgumentCaptor.forClass(List.class);
        verify(posting).receiveIntoLotsAll(intoLots.capture());
        assertThat(intoLots.getValue()).singleElement().satisfies(p ->
                assertThat(p.quantities()).containsExactlyEntriesOf(Map.of(StockStatus.AVAILABLE, 2)));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NewLotPosting>> newLots = ArgumentCaptor.forClass(List.class);
        verify(posting).receiveNewLotsAll(newLots.capture());
        assertThat(newLots.getValue()).singleElement().satisfies(p -> {
            assertThat(p.productId()).isEqualTo(P2);
            assertThat(p.quantities()).containsExactlyEntriesOf(Map.of(StockStatus.AWAITING_SUPPLIER_RETURN, 1));
        });
    }

    @Test
    @DisplayName("UTCID06 A: Line 12 also awaiting decision but omitted -> 400 MSG139, nothing posted")
    void utcid06_incompleteDecisionRefused() {
        line12.record(5, 6, 0, 0, null, null, null);
        line12.settleExcess(1);

        assertBusiness(() -> service.decideExcess(owner, 1L, req(line(11L, Choice.ACCEPTED))),
                HttpStatus.BAD_REQUEST, "MSG139");
        verify(posting, never()).receiveIntoLotsAll(anyList());
        verify(posting, never()).receiveNewLotsAll(anyList());
    }

    @Test
    @DisplayName("UTCID07 A: Unknown lineId 21 -> 400 MSG136")
    void utcid07_unknownLineIdRefused() {
        assertBusiness(() -> service.decideExcess(owner, 1L, req(line(21L, Choice.ACCEPTED))),
                HttpStatus.BAD_REQUEST, "MSG136");
    }

    @Test
    @DisplayName("UTCID08 A: Line 11 excess already ACCEPTED -> 409 MSG29, no second posting")
    void utcid08_alreadyDecidedLineRefused() {
        line11.decideExcess(ExcessDecision.ACCEPTED);

        assertBusiness(() -> service.decideExcess(owner, 1L, req(line(11L, Choice.REJECTED))),
                HttpStatus.CONFLICT, "MSG29");
        verify(posting, never()).receiveIntoLotsAll(anyList());
    }

    @Test
    @DisplayName("UTCID09 A: GRN 1 status AWAITING_CONFIRMATION -> 409 MSG29")
    void utcid09_unconfirmedReceiptRefused() {
        with(grn1, "status", GoodsReceiptNoteStatus.AWAITING_CONFIRMATION);

        assertBusiness(() -> service.decideExcess(owner, 1L, req(line(11L, Choice.ACCEPTED))),
                HttpStatus.CONFLICT, "MSG29");
    }

    @Test
    @DisplayName("UTCID10 A: Unknown GRN 99999 -> 404 MSG132")
    void utcid10_unknownGrnNotFound() {
        assertBusiness(() -> service.decideExcess(owner, 99999L, req(line(11L, Choice.ACCEPTED))),
                HttpStatus.NOT_FOUND, "MSG132");
    }
}
