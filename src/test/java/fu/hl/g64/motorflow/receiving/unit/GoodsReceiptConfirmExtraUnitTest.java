package fu.hl.g64.motorflow.receiving.unit;

import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyCase;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyResolutionEvent;
import fu.hl.g64.motorflow.discrepancy.entity.enums.ResolutionType;
import fu.hl.g64.motorflow.inventory.dto.NewLotPosting;
import fu.hl.g64.motorflow.receiving.dto.GoodsReceiptDetail;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNote;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNoteLine;
import fu.hl.g64.motorflow.receiving.entity.enums.GoodsReceiptNoteStatus;
import fu.hl.g64.motorflow.receiving.entity.enums.PurchaseOrderStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.with;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Legacy GoodsReceiptServiceImpl.confirm test cases outside the Report 5.1 sheet.
 */
class GoodsReceiptConfirmExtraUnitTest extends GoodsReceiptUnitTestBase {

    private GoodsReceiptNote grn;
    private DiscrepancyCase case77;

    @BeforeEach
    void data() {
        with(order, "status", PurchaseOrderStatus.RECEIVING);
        grn = withId(GoodsReceiptNote.supplierDelivery(30, "PX-001", NOW.toLocalDate(), null, null, NOW.withHour(8)),
                50);
        grnLines.add(recorded(1, PAD, 60000, 10, 10, 0, 0));
        grnLines.add(recorded(2, OIL, 70000, 5, 5, 0, 0));
        grn.submitResult(7, null, null, NOW.withHour(8).plusMinutes(30));
        when(receipts.findPurchaseOrderIdOf(anyLong())).thenReturn(Optional.empty());
        when(receipts.findPurchaseOrderIdOf(50L)).thenReturn(Optional.of(30L));
        when(orders.findByIdForUpdate(30L)).thenAnswer(inv -> Optional.of(order));
        when(receipts.findByIdForUpdate(50L)).thenAnswer(inv -> Optional.of(grn));
        case77 = withId(DiscrepancyCase.supplier(40, PAD, 3, 0, 0, 3, NOW.minusDays(1)), 77);
        when(discrepancies.findAllByIdForUpdate(any())).thenAnswer(inv -> List.of(case77));
        when(discrepancies.findAllById(any())).thenAnswer(inv -> List.of(case77));
    }

    private static GoodsReceiptNoteLine recorded(long id, long productId, long price, int document, int delivered,
                                                 int wrong, int damaged) {
        GoodsReceiptNoteLine line = withId(GoodsReceiptNoteLine.expected(50, productId, price, document), id);
        line.record(document, delivered, wrong, damaged, null, null, null);
        return line;
    }

    @Test
    @DisplayName("Extra B: part 11 not delivered at all -> only 1 lot created, case part 11 short 5")
    void zeroDeliveredLineSkipsLotCreation() {
        grnLines.set(1, recorded(2, OIL, 70000, 5, 0, 0, 0));

        GoodsReceiptDetail result = service.confirm(manager, 50);

        assertThat(result.status()).isEqualTo(GoodsReceiptNoteStatus.CONFIRMED);
        assertThat(result.lines().get(1).shortQty()).isEqualTo(5);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<NewLotPosting>> lots = ArgumentCaptor.forClass(List.class);
        verify(posting).receiveNewLotsAll(lots.capture());
        assertThat(lots.getValue()).hasSize(1);
        assertThat(openedCases).singleElement().satisfies(c -> {
            assertThat(c.getProductId()).isEqualTo(OIL);
            assertThat(c.getShortQty()).isEqualTo(5);
        });
    }

    @Test
    @DisplayName("Extra B: partial replacement delivery brought 1 of 3 -> confirmed with 1, no new case")
    void partialReplacementConfirmedWithoutNewCase() {
        grnLines.clear();
        grnLines.add(recorded(1, PAD, 60000, 3, 1, 0, 0));
        replacements.add(withId(DiscrepancyResolutionEvent.pending(77, ResolutionType.REPLACEMENT_RECEIVED, 3, 50L,
                null, 7, NOW.withHour(8)), 900));

        GoodsReceiptDetail result = service.confirm(manager, 50);

        assertThat(result.replacement()).isTrue();
        assertThat(result.openDiscrepancies()).isZero();
        assertThat(result.lines()).extracting(GoodsReceiptDetail.Line::productId, GoodsReceiptDetail.Line::toStockQty)
                .containsExactly(tuple(PAD, 1));
        assertThat(openedCases).isEmpty();
        assertThat(replacements.get(0).getQuantity()).isEqualTo(1);
    }
}
