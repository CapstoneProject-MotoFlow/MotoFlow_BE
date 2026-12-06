package fu.hl.g64.motorflow.stockcount.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.inventory.entity.StockCount;
import fu.hl.g64.motorflow.inventory.entity.enums.CountType;
import fu.hl.g64.motorflow.inventory.entity.enums.ScopeType;
import fu.hl.g64.motorflow.operation.entity.WarehouseTask;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.stockcount.dto.StockCountLinesSaveRequest.Line;
import fu.hl.g64.motorflow.stockcount.dto.StockCountSubmitRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.TODAY;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.auth;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Legacy StockCount.submit test cases retained outside Report 5.1 sheet mapping. */
class StockCountSubmitExtraUnitTest extends StockCountUnitTestBase {

    private final AuthenticatedUser bmStore2 = auth(21, Role.BRANCH_MANAGER, 2L);

    @BeforeEach
    void setup() {
        StockCount count = registerCount(StockCount.create(2L, 11L, null, CountType.CYCLE, TODAY, ScopeType.WHOLE,
                null, null, 21L, NOW));
        count.startCounting(NOW);
        line(1, P1, 501L, 4, 0);
        line(2, P2, null, 10, 0);
        WarehouseTask task = WarehouseTask.assign(TaskType.COUNTING, 1L, 2L, 31L, 21L, NOW);
        when(tasks.findHistory(TaskType.COUNTING, 1L)).thenReturn(List.of(task));
    }

    @Test
    @DisplayName("Extra A: BM of store 2 does not hold the counting task -> MSG238")
    void bmWithoutTaskForbidden() {
        assertBusiness(() -> service.submit(bmStore2, 1,
                        new StockCountSubmitRequest(List.of(new Line(1L, 4, null), new Line(2L, 10, null)))),
                HttpStatus.FORBIDDEN, "MSG238");
        verify(warehouseTasks, never()).submitResult(any(), any(), anyLong());
        verify(notifications, never()).notifyStoreManagers(anyLong(), anyString(), anyString(), anyString(),
                anyLong());
    }
}
