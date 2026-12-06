package fu.hl.g64.motorflow.stockcount.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.inventory.entity.StockCount;
import fu.hl.g64.motorflow.inventory.entity.StockCountLine;
import fu.hl.g64.motorflow.inventory.entity.enums.CountType;
import fu.hl.g64.motorflow.inventory.entity.enums.ScopeType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockCountStatus;
import fu.hl.g64.motorflow.operation.entity.WarehouseTask;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.stockcount.dto.StockCountConfirmRequest;
import fu.hl.g64.motorflow.stockcount.dto.StockCountConfirmRequest.Reason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.auth;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Legacy StockCount.confirm test cases retained outside Report 5.1 sheet mapping. */
class StockCountConfirmExtraUnitTest extends StockCountUnitTestBase {

    private static final LocalDate YESTERDAY = LocalDate.of(2026, 11, 17);

    private final AuthenticatedUser bmStore2 = auth(21, Role.BRANCH_MANAGER, 2L);
    private final AuthenticatedUser owner = auth(1, Role.OWNER, null);

    private StockCount count;

    @BeforeEach
    void setup() {
        count = registerCount(StockCount.create(2L, 11L, null, CountType.CYCLE, YESTERDAY, ScopeType.WHOLE,
                null, null, 21L, NOW));
        count.startCounting(NOW);
        WarehouseTask task = WarehouseTask.assign(TaskType.COUNTING, 1L, 2L, 31L, 21L, NOW);
        task.submitResult(NOW);
        when(tasks.findOpenForUpdate(TaskType.COUNTING, 1L)).thenAnswer(inv -> Optional.of(task));
        StockCountLine l1 = line(1, P1, null, 10, 0);
        l1.record(10, 0, 31L, NOW);
    }

    private void assertNotConfirmed() {
        assertThat(count.getStatus()).isNotIn(StockCountStatus.COMPLETED, StockCountStatus.AWAITING_APPROVAL);
        verify(warehouseTasks, never()).confirmResult(any(), any(), anyLong());
        verify(lines, never()).deleteAllInBatch(any());
        verify(notifications, never()).notifyOwners(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    @DisplayName("Extra A: Owner does not confirm results -> MSG05")
    void ownerForbidden() {
        assertBusiness(() -> service.confirm(owner, 1, new StockCountConfirmRequest(List.of(), List.of())),
                HttpStatus.FORBIDDEN, "MSG05");
        assertNotConfirmed();
    }

    @Test
    @DisplayName("Extra A: count 1 is still DRAFT -> MSG235")
    void draftCountRefused() {
        count = registerCount(StockCount.create(2L, 11L, null, CountType.CYCLE, YESTERDAY, ScopeType.WHOLE, null,
                null, 21L, NOW));
        assertBusiness(() -> service.confirm(bmStore2, 1, new StockCountConfirmRequest(List.of(), List.of())),
                HttpStatus.CONFLICT, "MSG235");
        assertNotConfirmed();
    }

    @Test
    @DisplayName("Extra A: L2's reason is blank -> MSG236")
    void blankReasonRefused() {
        StockCountLine l2 = line(2, P2, null, 12, 0);
        l2.record(10, 0, 31L, NOW);
        assertBusiness(() -> service.confirm(bmStore2, 1,
                        new StockCountConfirmRequest(List.of(), List.of(new Reason(2L, "   ")))),
                HttpStatus.CONFLICT, "MSG236");
        assertNotConfirmed();
    }

    @Test
    @DisplayName("Extra A: removing L9 of another count -> MSG236")
    void removingLineOfAnotherCountRefused() {
        assertBusiness(() -> service.confirm(bmStore2, 1, new StockCountConfirmRequest(List.of(9L), List.of())),
                HttpStatus.CONFLICT, "MSG236");
        assertNotConfirmed();
    }
}
