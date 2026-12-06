package fu.hl.g64.motorflow.stockcount.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.inventory.entity.StockCount;
import fu.hl.g64.motorflow.inventory.entity.StockCountLine;
import fu.hl.g64.motorflow.inventory.entity.enums.CountType;
import fu.hl.g64.motorflow.inventory.entity.enums.ScopeType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockCountStatus;
import fu.hl.g64.motorflow.inventory.repository.LotBalanceRepository.CountedLot;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.stockcount.dto.StockCountApproveRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.auth;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Legacy StockCount.approve test cases retained outside Report 5.1 sheet mapping. */
class StockCountApproveExtraUnitTest extends StockCountUnitTestBase {

    private static final long LOT_A = 501;
    private static final LocalDate COUNT_DATE = LocalDate.of(2026, 11, 17);

    private final AuthenticatedUser owner = auth(1, Role.OWNER, null);
    private StockCount count;
    private final List<CountedLot> heldLots = new ArrayList<>();

    @BeforeEach
    void setup() {
        count = registerCount(StockCount.create(2L, 11L, null, CountType.CYCLE, COUNT_DATE, ScopeType.WHOLE, null,
                null, 21L, NOW));
        count.startCounting(NOW);
        count.confirm(21L, true, NOW);
        when(lotBalances.findCountedLots(eq(2L), anyCollection())).thenAnswer(inv -> heldLots);
    }

    private void counted(long id, int book, int qty) {
        StockCountLine l = line(id, P1, LOT_A, book, 0);
        l.record(qty, 0, 31L, NOW);
        l.explain("Lệch kiểm kê");
    }

    @Test
    @DisplayName("Extra N: every line matches the book; nothing is posted")
    void matchedLinesPostNothing() {
        counted(1, 4, 4);
        heldLots.add(countedLot(P1, LOT_A, 4, 0));

        service.approve(owner, 1, new StockCountApproveRequest(null));

        assertThat(count.getStatus()).isEqualTo(StockCountStatus.COMPLETED);
        verify(notifications).notifyStoreManagers(eq(2L), eq("STOCK_COUNT_APPROVED"), anyString(), anyString(),
                eq(1L));
        verify(posting, never()).adjustLotsAll(any());
        verify(posting, never()).receiveNewLotsAll(any());
    }

    @Test
    @DisplayName("Extra B: a blank decision reason is saved as null")
    void blankDecisionReasonSavedAsNull() {
        counted(1, 4, 3);
        heldLots.add(countedLot(P1, LOT_A, 4, 0));

        service.approve(owner, 1, new StockCountApproveRequest("   "));

        assertThat(count.getStatus()).isEqualTo(StockCountStatus.COMPLETED);
        assertThat(count.getDecisionReason()).isNull();
    }
}
