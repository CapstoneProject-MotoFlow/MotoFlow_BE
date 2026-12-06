package fu.hl.g64.motorflow.stockcount.unit;

import fu.hl.g64.motorflow.inventory.entity.StockCount;
import fu.hl.g64.motorflow.inventory.entity.StockCountLine;
import fu.hl.g64.motorflow.inventory.entity.enums.CountType;
import fu.hl.g64.motorflow.inventory.entity.enums.ScopeType;
import fu.hl.g64.motorflow.operation.entity.WarehouseTask;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.stockcount.dto.StockCountDetailResponse;
import fu.hl.g64.motorflow.stockcount.dto.StockCountLinesSaveRequest.Line;
import fu.hl.g64.motorflow.stockcount.dto.StockCountSubmitRequest;
import fu.hl.g64.motorflow.stockcount.helper.StockCountAccess.Viewer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.util.List;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Report 5.1, sheet StockCount.submit: StockCountServiceImpl.submit(user, id, request), UTCID01-14.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class StockCountSubmitUnitTest extends StockCountSheetUnitTestBase {

    private static final LocalDate COUNT_DATE = LocalDate.of(2026, 11, 27);

    private StockCount count;
    private WarehouseTask task;
    private StockCountLine l11, l12, l13;

    @BeforeEach
    void submitData() {
        count = registerCount(1L, StockCount.create(2L, 11L, null, CountType.CYCLE, COUNT_DATE, ScopeType.WHOLE,
                null, null, 21L, NOW));
        count.startCounting(NOW);
        l11 = line(11L, 1L, P1, null, null, 10, 0);
        l12 = line(12L, 1L, P2, 3L, LocalDate.of(2027, 6, 1), 3, 0);
        l13 = line(13L, 1L, P2, 4L, LocalDate.of(2027, 9, 1), 5, 0);
        task = WarehouseTask.assign(TaskType.COUNTING, 1L, 2L, 23L, 21L, NOW);
        when(tasks.findHistory(TaskType.COUNTING, 1L)).thenAnswer(inv -> List.of(task));
    }

    private static StockCountSubmitRequest body(Line... lines) {
        return new StockCountSubmitRequest(List.of(lines));
    }

    private static Line item(long id, int counted, int damaged) {
        return new Line(id, counted, damaged);
    }

    private void assertSubmitted(StockCountDetailResponse result) {
        assertThat(result).isSameAs(detail);
        verify(warehouseTasks).submitResult(nvCg2, TaskType.COUNTING, 1L);
        verify(notifications).notifyStoreManagers(eq(2L), eq("STOCK_COUNT_SUBMITTED"), anyString(),
                eq("STOCK_COUNT"), eq(1L));
    }

    private void assertNotSubmitted() {
        verify(warehouseTasks, never()).submitResult(any(), any(), anyLong());
        verify(notifications, never()).notifyStoreManagers(anyLong(), anyString(), anyString(), anyString(),
                anyLong());
    }

    @Test
    @DisplayName("UTCID01 N: nv.cg2 submits lines 11=10, 12=3, 13=5 -> saved, task RESULT_SUBMITTED, BM notified")
    void utcid01_submitsAllLinesMatched() {
        assertSubmitted(service.submit(nvCg2, 1L, body(item(11, 10, 0), item(12, 3, 0), item(13, 5, 0))));
        assertThat(l11.getCountedQty()).isEqualTo(10);
        assertThat(l12.getCountedQty()).isEqualTo(3);
        assertThat(l13.getCountedQty()).isEqualTo(5);
        assertThat(l11.getCountedBy()).isEqualTo(23L);
    }

    @Test
    @DisplayName("UTCID02 N: 11=8/0 (-2) and 13=5/1 -> difference/damaged recorded, Viewer.COUNTER hides book")
    void utcid02_recordsDifferenceAndDamagedWithCounterViewer() {
        assertSubmitted(service.submit(nvCg2, 1L, body(item(11, 8, 0), item(13, 5, 1))));
        assertThat(l11.difference()).isEqualTo(-2);
        assertThat(l13.getDamagedQty()).isEqualTo(1);
        verify(mapper).toDetail(count, Viewer.COUNTER);
    }

    @Test
    @DisplayName("UTCID03 N: saved drafts kept when submitting empty []")
    void utcid03_emptyLinesKeepsSavedDrafts() {
        l11.record(10, 0, 23L, NOW);
        l12.record(3, 0, 23L, NOW);
        l13.record(5, 0, 23L, NOW);

        assertSubmitted(service.submit(nvCg2, 1L, new StockCountSubmitRequest(List.of())));
        assertThat(l11.getCountedQty()).isEqualTo(10);
        assertThat(l12.getCountedQty()).isEqualTo(3);
        assertThat(l13.getCountedQty()).isEqualTo(5);
    }

    @Test
    @DisplayName("UTCID04 N: recount asked for line 11 only -> nv.cg2 submits line 11=9")
    void utcid04_recountRequestedLineSaved() {
        l11.requestRecount("Đếm lại");

        assertSubmitted(service.submit(nvCg2, 1L, body(item(11, 9, 0))));
        assertThat(l11.getCountedQty()).isEqualTo(9);
    }

    @Test
    @DisplayName("UTCID05 B: line 12 counted 0 -> saved 0")
    void utcid05_zeroCountedSaved() {
        assertSubmitted(service.submit(nvCg2, 1L, body(item(12, 0, 0))));
        assertThat(l12.getCountedQty()).isZero();
    }

    @Test
    @DisplayName("UTCID06 B: line 13 counted 5, damaged 5 -> damaged 5 saved")
    void utcid06_damagedEqualToCountedSaved() {
        assertSubmitted(service.submit(nvCg2, 1L, body(item(13, 5, 5))));
        assertThat(l13.getDamagedQty()).isEqualTo(5);
    }

    @Test
    @DisplayName("UTCID07 B: line 13 counted 5, damaged 6 -> 400 MSG266")
    void utcid07_damagedExceedingCountedRefused() {
        assertBusiness(() -> service.submit(nvCg2, 1L, body(item(13, 5, 6))), HttpStatus.BAD_REQUEST, "MSG266");
        assertNotSubmitted();
        assertThat(l13.isCounted()).isFalse();
    }

    @Test
    @DisplayName("UTCID08 B: line 11 counted -1 -> 400 MSG237")
    void utcid08_negativeCountedRefused() {
        assertBusiness(() -> service.submit(nvCg2, 1L, body(item(11, -1, 0))), HttpStatus.BAD_REQUEST, "MSG237");
        assertNotSubmitted();
    }

    @Test
    @DisplayName("UTCID09 A: line 21 belongs to another count -> 400 MSG237")
    void utcid09_foreignLineRefused() {
        assertBusiness(() -> service.submit(nvCg2, 1L, body(item(21, 1, 0))), HttpStatus.BAD_REQUEST, "MSG237");
        assertNotSubmitted();
    }

    @Test
    @DisplayName("UTCID10 A: recount asked on line 11, nv.cg2 submits line 13 -> 400 MSG237")
    void utcid10_nonRecountLineDuringRecountRefused() {
        l11.requestRecount("Đếm lại");

        assertBusiness(() -> service.submit(nvCg2, 1L, body(item(13, 4, 0))), HttpStatus.BAD_REQUEST, "MSG237");
        assertNotSubmitted();
    }

    @Test
    @DisplayName("UTCID11 A: nv.cg1 (22) does not hold counting task -> 403 MSG238")
    void utcid11_unassignedStaffForbidden() {
        assertBusiness(() -> service.submit(nvCg1, 1L, body(item(11, 10, 0))), HttpStatus.FORBIDDEN, "MSG238");
        assertNotSubmitted();
    }

    @Test
    @DisplayName("UTCID12 A: task already RESULT_SUBMITTED -> 409 MSG235")
    void utcid12_alreadySubmittedTaskRefused() {
        task.submitResult(NOW);

        assertBusiness(() -> service.submit(nvCg2, 1L, body(item(11, 10, 0))), HttpStatus.CONFLICT, "MSG235");
        assertNotSubmitted();
    }

    @Test
    @DisplayName("UTCID13 A: count still DRAFT -> 409 MSG235")
    void utcid13_draftCountRefused() {
        count = registerCount(1L, StockCount.create(2L, 11L, null, CountType.CYCLE, COUNT_DATE, ScopeType.WHOLE,
                null, null, 21L, NOW));

        assertBusiness(() -> service.submit(nvCg2, 1L, body(item(11, 10, 0))), HttpStatus.CONFLICT, "MSG235");
        assertNotSubmitted();
    }

    @Test
    @DisplayName("UTCID14 A: count 99999 not found -> 404 MSG245")
    void utcid14_unknownCountNotFound() {
        assertBusiness(() -> service.submit(nvCg2, 99999L, body(item(11, 10, 0))), HttpStatus.NOT_FOUND, "MSG245");
        assertNotSubmitted();
    }
}
