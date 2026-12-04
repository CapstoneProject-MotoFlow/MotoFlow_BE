package fu.hl.g64.motorflow.receiving.unit;

import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.receiving.dto.GoodsReceiptDetail;
import fu.hl.g64.motorflow.receiving.dto.InspectionResultRequest;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNote;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNoteLine;
import fu.hl.g64.motorflow.receiving.entity.enums.GoodsReceiptNoteStatus;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Report 5.1, sheet GoodsReceipt.recordResult: GoodsReceiptServiceImpl.recordResult(user, id, request), UTCID01-17.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class GoodsReceiptRecordResultUnitTest extends GoodsReceiptSheetUnitTestBase {

    private GoodsReceiptNote grn1;
    private GoodsReceiptNoteLine line11, line12;

    @BeforeEach
    void grn1Data() {
        grn1 = withId(GoodsReceiptNote.supplierDelivery(1L, "PX-001", NOW.toLocalDate(), null, null,
                NOW.minusHours(1)), 1L);
        line11 = withId(GoodsReceiptNoteLine.expected(1L, P1, 60_000L, 10), 11L);
        line12 = withId(GoodsReceiptNoteLine.expected(1L, P2, 25_000L, 5), 12L);
        allReceipts.put(1L, grn1);
        linesByReceipt.put(1L, List.of(line11, line12));
    }

    private static InspectionResultRequest.Line line(long lineId, Integer docQty, int delivered, Integer wrong,
                                                     Integer damaged, LocalDate mfg, LocalDate exp) {
        return new InspectionResultRequest.Line(lineId, docQty, delivered, wrong, damaged, null, mfg, exp);
    }

    private static InspectionResultRequest.Line line(long lineId, int delivered) {
        return line(lineId, null, delivered, null, null, null, null);
    }

    private static InspectionResultRequest req(LocalDateTime arrivedAt, String note,
                                               InspectionResultRequest.Line... lines) {
        return new InspectionResultRequest(arrivedAt, List.of(lines), List.of(), note);
    }

    private void assertRefused(AuthenticatedUser user, long id, InspectionResultRequest request, HttpStatus status,
                               String code) {
        assertBusiness(() -> service.recordResult(user, id, request), status, code);
        verify(warehouseTasks, never()).submitResult(any(), any(), anyLong());
    }

    @Test
    @DisplayName("UTCID01 N: Full delivery passed -> AWAITING_CONFIRMATION, task submitted, BM notified")
    void utcid01_fullDeliveryPassed() {
        GoodsReceiptDetail detail = service.recordResult(staff23, 1L,
                req(null, null, line(11L, 10), line(12L, 5)));

        assertThat(detail.status()).isEqualTo(GoodsReceiptNoteStatus.AWAITING_CONFIRMATION);
        assertThat(detail.lines().get(0).passedQty()).isEqualTo(10);
        assertThat(detail.lines().get(1).passedQty()).isEqualTo(5);
        verify(warehouseTasks).submitResult(staff23, TaskType.INSPECTION, 1L);
        verify(notifications).notifyStoreManagers(eq(2L), eq("GOODS_RECEIPT_SUBMITTED"), anyString(), anyString(),
                eq(1L));
    }

    @Test
    @DisplayName("UTCID02 N: P1 delivered 10 (wrong 1, damaged 2) -> passed 7, note saved")
    void utcid02_wrongAndDamagedComputedIntoPassed() {
        GoodsReceiptDetail detail = service.recordResult(staff23, 1L,
                req(null, "1 sai mã, 2 hộp móp",
                        line(11L, null, 10, 1, 2, null, null), line(12L, 5)));

        assertThat(detail.inspectionNote()).isEqualTo("1 sai mã, 2 hộp móp");
        assertThat(detail.lines().get(0).passedQty()).isEqualTo(7);
        assertThat(detail.lines().get(0).wrongItemQty()).isEqualTo(1);
        assertThat(detail.lines().get(0).damagedQty()).isEqualTo(2);
    }

    @Test
    @DisplayName("UTCID03 N: P1 delivered 8 of 10 -> passed 8, short 2")
    void utcid03_shortDeliveryComputed() {
        GoodsReceiptDetail detail = service.recordResult(staff23, 1L,
                req(null, "Thiếu 2 P1", line(11L, 8), line(12L, 5)));

        assertThat(detail.lines().get(0).passedQty()).isEqualTo(8);
        assertThat(detail.lines().get(0).shortQty()).isEqualTo(2);
    }

    @Test
    @DisplayName("UTCID04 N: P1 delivered 12 -> passed 12, excess 2 previewed, nothing posted to stock")
    void utcid04_excessPreviewedWithoutPosting() {
        GoodsReceiptDetail detail = service.recordResult(staff23, 1L,
                req(null, "Thừa 2 P1", line(11L, 12), line(12L, 5)));

        assertThat(detail.lines().get(0).passedQty()).isEqualTo(12);
        assertThat(detail.lines().get(0).toStockQty()).isEqualTo(10);
        assertThat(detail.lines().get(0).excessQty()).isEqualTo(2);
        verify(posting, never()).receiveNewLotsAll(anyList());
    }

    @Test
    @DisplayName("UTCID05 N: P2 omitted from request -> P2 recorded delivered 0, short 5")
    void utcid05_omittedLineRecordedZero() {
        GoodsReceiptDetail detail = service.recordResult(staff23, 1L,
                req(null, "Chưa giao P2", line(11L, 10)));

        assertThat(detail.lines().get(0).passedQty()).isEqualTo(10);
        assertThat(detail.lines().get(1).deliveredQty()).isZero();
        assertThat(detail.lines().get(1).shortQty()).isEqualTo(5);
    }

    @Test
    @DisplayName("UTCID06 N: Inspector updates documentQty=9 and deliveredQty=9 -> no difference, null note allowed")
    void utcid06_matchingUpdatedDocumentQtyNeedsNoNote() {
        GoodsReceiptDetail detail = service.recordResult(staff23, 1L,
                req(null, null, line(11L, 9, 9, null, null, null, null), line(12L, 5)));

        assertThat(detail.status()).isEqualTo(GoodsReceiptNoteStatus.AWAITING_CONFIRMATION);
        assertThat(detail.lines().get(0).documentQty()).isEqualTo(9);
        assertThat(detail.lines().get(0).shortQty()).isZero();
    }

    @Test
    @DisplayName("UTCID07 N: GRN in AWAITING_RECOUNT -> resubmitted to AWAITING_CONFIRMATION")
    void utcid07_awaitingRecountResubmitted() {
        with(grn1, "status", GoodsReceiptNoteStatus.AWAITING_RECOUNT);

        GoodsReceiptDetail detail = service.recordResult(staff23, 1L,
                req(null, null, line(11L, 10), line(12L, 5)));

        assertThat(detail.status()).isEqualTo(GoodsReceiptNoteStatus.AWAITING_CONFIRMATION);
    }

    @Test
    @DisplayName("UTCID08 B: All 10 of P1 damaged -> passed 0, damaged 10")
    void utcid08_allDamagedLeavesZeroPassed() {
        GoodsReceiptDetail detail = service.recordResult(staff23, 1L,
                req(null, "10 hộp móp", line(11L, null, 10, null, 10, null, null), line(12L, 5)));

        assertThat(detail.lines().get(0).passedQty()).isZero();
        assertThat(detail.lines().get(0).damagedQty()).isEqualTo(10);
    }

    @Test
    @DisplayName("UTCID09 B: wrong 6 + damaged 5 > delivered 10 -> 400 MSG27, not saved")
    void utcid09_wrongPlusDamagedExceedsDeliveredRefused() {
        assertRefused(staff23, 1L,
                req(null, "Sai 6, hỏng 5", line(11L, null, 10, 6, 5, null, null), line(12L, 5)),
                HttpStatus.BAD_REQUEST, "MSG27");
        assertThat(grn1.getStatus()).isEqualTo(GoodsReceiptNoteStatus.AWAITING_INSPECTION);
    }

    @Test
    @DisplayName("UTCID10 A: Difference present without inspectionNote -> 400 MSG265")
    void utcid10_missingNoteOnShortageRefused() {
        assertRefused(staff23, 1L, req(null, null, line(11L, 8), line(12L, 5)),
                HttpStatus.BAD_REQUEST, "MSG265");
    }

    @Test
    @DisplayName("UTCID11 B: expiryDate 2026-10-31 before manufactureDate 2026-11-01 -> 400 MSG137")
    void utcid11_expiryBeforeManufactureRefused() {
        assertRefused(staff23, 1L,
                req(null, null,
                        line(11L, null, 10, null, null, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 10, 31)),
                        line(12L, 5)),
                HttpStatus.BAD_REQUEST, "MSG137");
    }

    @Test
    @DisplayName("UTCID12 A: arrivedAt 2026-11-28T09:00 in future -> 400 MSG138")
    void utcid12_futureArrivedAtRefused() {
        assertRefused(staff23, 1L,
                req(LocalDateTime.of(2026, 11, 28, 9, 0), null, line(11L, 10), line(12L, 5)),
                HttpStatus.BAD_REQUEST, "MSG138");
    }

    @Test
    @DisplayName("UTCID13 B: Document qty 0 and delivered qty 0 on all lines -> 400 MSG140")
    void utcid13_nothingDeliveredOrDocumentedRefused() {
        linesByReceipt.put(1L, List.of(
                withId(GoodsReceiptNoteLine.expected(1L, P1, 60_000L, 0), 11L),
                withId(GoodsReceiptNoteLine.expected(1L, P2, 25_000L, 0), 12L)));

        assertRefused(staff23, 1L, req(null, null, line(11L, 0), line(12L, 0)),
                HttpStatus.BAD_REQUEST, "MSG140");
    }

    @Test
    @DisplayName("UTCID14 A: LineId 21 not on GRN 1 -> 400 MSG136")
    void utcid14_unknownLineIdRefused() {
        assertRefused(staff23, 1L, req(null, null, line(21L, 10)),
                HttpStatus.BAD_REQUEST, "MSG136");
    }

    @Test
    @DisplayName("UTCID15 A: GRN 1 already AWAITING_CONFIRMATION -> 409 MSG29")
    void utcid15_wrongStatusRefused() {
        with(grn1, "status", GoodsReceiptNoteStatus.AWAITING_CONFIRMATION);

        assertRefused(staff23, 1L, req(null, null, line(11L, 10), line(12L, 5)),
                HttpStatus.CONFLICT, "MSG29");
    }

    @Test
    @DisplayName("UTCID16 A: Staff 22 does not hold inspection task -> 403 MSG05")
    void utcid16_nonAssigneeForbidden() {
        doThrow(new BusinessException(HttpStatus.FORBIDDEN, "MSG05"))
                .when(warehouseTasks).requireAssignee(staff22, TaskType.INSPECTION, 1L);

        assertRefused(staff22, 1L, req(null, null, line(11L, 10), line(12L, 5)),
                HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID17 A: Unknown GRN 99999 -> 404 MSG132")
    void utcid17_unknownGrnNotFound() {
        assertRefused(staff23, 99999L, req(null, null, line(11L, 10), line(12L, 5)),
                HttpStatus.NOT_FOUND, "MSG132");
    }
}
