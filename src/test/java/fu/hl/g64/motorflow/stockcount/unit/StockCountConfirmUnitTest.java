package fu.hl.g64.motorflow.stockcount.unit;

import fu.hl.g64.motorflow.inventory.entity.StockCount;
import fu.hl.g64.motorflow.inventory.entity.StockCountLine;
import fu.hl.g64.motorflow.inventory.entity.enums.CountType;
import fu.hl.g64.motorflow.inventory.entity.enums.InventoryPeriodStatus;
import fu.hl.g64.motorflow.inventory.entity.enums.ScopeType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockCountStatus;
import fu.hl.g64.motorflow.operation.entity.WarehouseTask;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.stockcount.dto.StockCountConfirmRequest;
import fu.hl.g64.motorflow.stockcount.dto.StockCountConfirmRequest.Reason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Report 5.1, sheet StockCount.confirm: StockCountServiceImpl.confirm(user, id, request), UTCID01-14.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class StockCountConfirmUnitTest extends StockCountSheetUnitTestBase {

    private static final LocalDate COUNT_TODAY = LocalDate.of(2026, 11, 27);
    private static final LocalDate COUNT_TOMORROW = LocalDate.of(2026, 11, 28);

    private StockCount count;
    private WarehouseTask task;
    private StockCountLine l11, l12, l13;

    @BeforeEach
    void confirmData() {
        count = counting(COUNT_TODAY);
        task = WarehouseTask.assign(TaskType.COUNTING, 1L, 2L, 23L, 21L, NOW);
        task.submitResult(NOW);
        when(tasks.findOpenForUpdate(TaskType.COUNTING, 1L)).thenAnswer(inv -> Optional.of(task));

        l11 = counted(11L, P1, null, null, 10, 0, 10, 0);
        l12 = counted(12L, P2, 3L, LocalDate.of(2027, 6, 1), 3, 0, 3, 0);
        l13 = counted(13L, P2, 4L, LocalDate.of(2027, 9, 1), 5, 0, 5, 0);
    }

    private StockCount counting(LocalDate date) {
        StockCount created = registerCount(1L, StockCount.create(2L, 11L, null, CountType.CYCLE, date, ScopeType.WHOLE,
                null, null, 21L, NOW));
        created.startCounting(NOW);
        return created;
    }

    private StockCountLine counted(long id, long productId, Long lotId, LocalDate expiry, int book, int bookDamaged,
                                   int qty, int damaged) {
        StockCountLine l = line(id, 1L, productId, lotId, expiry, book, bookDamaged);
        l.record(qty, damaged, 23L, NOW);
        return l;
    }

    private static StockCountConfirmRequest plain() {
        return new StockCountConfirmRequest(List.of(), List.of());
    }

    private void assertNotConfirmed() {
        assertThat(count.getStatus()).isNotIn(StockCountStatus.COMPLETED, StockCountStatus.AWAITING_APPROVAL);
        verify(warehouseTasks, never()).confirmResult(any(), any(), anyLong());
        verify(lines, never()).deleteAllInBatch(any());
        verify(notifications, never()).notifyOwners(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("UTCID01 N: all lines match book -> COMPLETED, task confirmed, Owner notified STOCK_COUNT_COMPLETED")
    void utcid01_noDifferenceCompletesAndNotifiesOwner() {
        assertThat(service.confirm(bmCg, 1L, plain())).isSameAs(detail);

        assertThat(count.getStatus()).isEqualTo(StockCountStatus.COMPLETED);
        verify(warehouseTasks).confirmResult(bmCg, TaskType.COUNTING, 1L);
        verify(notifications).notifyOwners(eq("STOCK_COUNT_COMPLETED"), anyString(), eq("STOCK_COUNT"), eq(1L));
    }

    @Test
    @DisplayName("UTCID02 N: 11 counted 8 (-2) with reason \"Mất 2 bộ\" -> AWAITING_APPROVAL, Owner notified")
    void utcid02_quantityDifferenceSendsToOwnerWithReason() {
        l11.record(8, 0, 23L, NOW);

        service.confirm(bmCg, 1L, new StockCountConfirmRequest(List.of(), List.of(new Reason(11L, "Mất 2 bộ"))));

        assertThat(count.getStatus()).isEqualTo(StockCountStatus.AWAITING_APPROVAL);
        assertThat(l11.getReason()).isEqualTo("Mất 2 bộ");
        verify(notifications).notifyOwners(eq("STOCK_COUNT_AWAITING_APPROVAL"), anyString(), eq("STOCK_COUNT"), eq(1L));
    }

    @Test
    @DisplayName("UTCID03 N: 13 counted 5, damaged 1 with reason -> AWAITING_APPROVAL, Owner notified")
    void utcid03_damagedChangeSendsToOwnerWithReason() {
        l13.record(5, 1, 23L, NOW);

        service.confirm(bmCg, 1L, new StockCountConfirmRequest(List.of(), List.of(new Reason(13L, "1 hộp móp"))));

        assertThat(count.getStatus()).isEqualTo(StockCountStatus.AWAITING_APPROVAL);
        assertThat(l13.getReason()).isEqualTo("1 hộp móp");
        verify(notifications).notifyOwners(eq("STOCK_COUNT_AWAITING_APPROVAL"), anyString(), eq("STOCK_COUNT"), eq(1L));
    }

    @Test
    @DisplayName("UTCID04 N: line 12 uncounted & removed -> COMPLETED, deleted, Owner notified STOCK_COUNT_COMPLETED")
    void utcid04_removesUncountedLineAndCompletes() {
        l12.record(null, 0, 23L, NOW);

        service.confirm(bmCg, 1L, new StockCountConfirmRequest(List.of(12L), List.of()));

        assertThat(count.getStatus()).isEqualTo(StockCountStatus.COMPLETED);
        verify(lines).deleteAllInBatch(List.of(l12));
        verify(notifications).notifyOwners(eq("STOCK_COUNT_COMPLETED"), anyString(), eq("STOCK_COUNT"), eq(1L));
    }

    @Test
    @DisplayName("UTCID05 A: 11 counted 8 (-2) with no reason -> 409 MSG236")
    void utcid05_missingReasonRefused() {
        l11.record(8, 0, 23L, NOW);

        assertBusiness(() -> service.confirm(bmCg, 1L, plain()), HttpStatus.CONFLICT, "MSG236");
        assertNotConfirmed();
    }

    @Test
    @DisplayName("UTCID06 A: 12 uncounted and kept -> 409 MSG236")
    void utcid06_uncountedKeptLineRefused() {
        l12.record(null, 0, 23L, NOW);

        assertBusiness(() -> service.confirm(bmCg, 1L, plain()), HttpStatus.CONFLICT, "MSG236");
        assertNotConfirmed();
    }

    @Test
    @DisplayName("UTCID07 A: removing counted line 11 -> 409 MSG236")
    void utcid07_removingCountedLineRefused() {
        assertBusiness(() -> service.confirm(bmCg, 1L, new StockCountConfirmRequest(List.of(11L), List.of())),
                HttpStatus.CONFLICT, "MSG236");
        assertNotConfirmed();
    }

    @Test
    @DisplayName("UTCID08 B: removing all uncounted lines [11, 12, 13] -> 409 MSG236")
    void utcid08_removingAllLinesRefused() {
        l11.record(null, 0, 23L, NOW);
        l12.record(null, 0, 23L, NOW);
        l13.record(null, 0, 23L, NOW);

        assertBusiness(() -> service.confirm(bmCg, 1L,
                        new StockCountConfirmRequest(List.of(11L, 12L, 13L), List.of())),
                HttpStatus.CONFLICT, "MSG236");
        assertNotConfirmed();
    }

    @Test
    @DisplayName("UTCID09 A: already confirmed once before recount, trying to remove 12 -> 409 MSG243")
    void utcid09_removingLineAfterPriorConfirmationRefused() {
        with(count, "confirmedAt", NOW.minusHours(2));
        l12.record(null, 0, 23L, NOW);

        assertBusiness(() -> service.confirm(bmCg, 1L, new StockCountConfirmRequest(List.of(12L), List.of())),
                HttpStatus.CONFLICT, "MSG243");
        assertNotConfirmed();
    }

    @Test
    @DisplayName("UTCID10 A: task still ASSIGNED -> 409 MSG235")
    void utcid10_unsubmittedTaskRefused() {
        task = WarehouseTask.assign(TaskType.COUNTING, 1L, 2L, 23L, 21L, NOW);

        assertBusiness(() -> service.confirm(bmCg, 1L, plain()), HttpStatus.CONFLICT, "MSG235");
        assertNotConfirmed();
    }

    @Test
    @DisplayName("UTCID11 B: countDate 2026-11-28 (tomorrow) -> 409 MSG247")
    void utcid11_futureCountDateRefused() {
        count = counting(COUNT_TOMORROW);

        assertBusiness(() -> service.confirm(bmCg, 1L, plain()), HttpStatus.CONFLICT, "MSG247");
        assertNotConfirmed();
    }

    @Test
    @DisplayName("UTCID12 A: period 11 CLOSED -> 409 MSG232")
    void utcid12_closedPeriodRefused() {
        periodStatus.put(11L, InventoryPeriodStatus.CLOSED);

        assertBusiness(() -> service.confirm(bmCg, 1L, plain()), HttpStatus.CONFLICT, "MSG232");
        assertNotConfirmed();
    }

    @Test
    @DisplayName("UTCID13 A: bm.hd (store 3) confirms store 2 count -> 403 MSG05")
    void utcid13_otherStoreBmForbidden() {
        assertBusiness(() -> service.confirm(bmHd, 1L, plain()), HttpStatus.FORBIDDEN, "MSG05");
        assertNotConfirmed();
    }

    @Test
    @DisplayName("UTCID14 A: count 99999 not found -> 404 MSG245")
    void utcid14_unknownCountNotFound() {
        assertBusiness(() -> service.confirm(bmCg, 99999L, plain()), HttpStatus.NOT_FOUND, "MSG245");
        assertNotConfirmed();
    }
}
