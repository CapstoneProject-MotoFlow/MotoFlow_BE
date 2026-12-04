package fu.hl.g64.motorflow.receiving.unit;

import fu.hl.g64.motorflow.receiving.dto.GoodsReceiptDetail;
import fu.hl.g64.motorflow.receiving.dto.InspectionResultRequest;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNote;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNoteLine;
import fu.hl.g64.motorflow.receiving.entity.enums.GoodsReceiptNoteStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/**
 * Legacy GoodsReceiptServiceImpl.recordResult test cases outside the Report 5.1 sheet.
 */
class GoodsReceiptRecordResultExtraUnitTest extends GoodsReceiptUnitTestBase {

    private static final LocalDate MADE = LocalDate.of(2026, 9, 1);

    private GoodsReceiptNote grn;

    @BeforeEach
    void data() {
        grn = withId(GoodsReceiptNote.supplierDelivery(30, "PX-001", NOW.toLocalDate(), null, null,
                NOW.withHour(8)), 50);
        grnLines.add(withId(GoodsReceiptNoteLine.expected(50, PAD, 60000L, 10), 1));
        grnLines.add(withId(GoodsReceiptNoteLine.expected(50, OIL, 70000L, 5), 2));
        when(receipts.findByIdForUpdate(anyLong())).thenReturn(Optional.empty());
        when(receipts.findByIdForUpdate(50L)).thenAnswer(inv -> Optional.of(grn));
    }

    @Test
    @DisplayName("Extra N: arrival time corrected to 07:00 and omitted line recorded as delivered 0")
    void arrivalTimeCorrected() {
        GoodsReceiptDetail result = service.recordResult(staff, 50,
                new InspectionResultRequest(NOW.withHour(7),
                        List.of(new InspectionResultRequest.Line(1L, null, 10, 0, 0, "L-2609", MADE, null)),
                        List.of(), "Thiếu nhớt"));

        assertThat(result.status()).isEqualTo(GoodsReceiptNoteStatus.AWAITING_CONFIRMATION);
        assertThat(result.arrivedAt()).isEqualTo(NOW.withHour(7));
        assertThat(result.lines().get(1).deliveredQty()).isZero();
        assertThat(result.lines().get(1).shortQty()).isEqualTo(5);
    }

    @Test
    @DisplayName("Extra B: no lot, manufacture or expiry date on line 1; no expiry on line 2")
    void optionalLotAndExpiryFieldsOmitted() {
        GoodsReceiptDetail result = service.recordResult(staff, 50,
                new InspectionResultRequest(null,
                        List.of(new InspectionResultRequest.Line(1L, null, 10, 0, 0, null, null, null),
                                new InspectionResultRequest.Line(2L, null, 5, 0, 0, "L-2609", MADE, null)),
                        List.of(), null));

        GoodsReceiptDetail.Line pad = result.lines().get(0);
        assertThat(pad.manufacturerLotNo()).isNull();
        assertThat(pad.manufactureDate()).isNull();
        assertThat(pad.expiryDate()).isNull();
        assertThat(result.lines().get(1).expiryDate()).isNull();
    }
}
