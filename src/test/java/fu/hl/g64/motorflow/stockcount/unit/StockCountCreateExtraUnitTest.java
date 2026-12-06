package fu.hl.g64.motorflow.stockcount.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.inventory.entity.StockCount;
import fu.hl.g64.motorflow.inventory.entity.StockCountLine;
import fu.hl.g64.motorflow.inventory.entity.enums.CountType;
import fu.hl.g64.motorflow.inventory.entity.enums.ScopeType;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.stockcount.dto.StockCountCreateRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.TODAY;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Legacy StockCount.create test cases retained outside Report 5.1 sheet mapping. */
class StockCountCreateExtraUnitTest extends StockCountUnitTestBase {

    private final AuthenticatedUser bmStore2 = auth(21, Role.BRANCH_MANAGER, 2L);

    @BeforeEach
    void setup() {
        when(countSheets.partsInScope(eq(2L), any(), any(), any(), anyList())).thenReturn(List.of(P1));
        when(lines.findPartsOnCounts(eq(2L), any(), any())).thenReturn(List.of());
        when(counts.save(any())).thenAnswer(inv -> withId(inv.<StockCount>getArgument(0), 1));
        when(countSheets.buildLines(any(), anyList())).thenReturn(List.of(StockCountLine.create(1L, P1, null, null)));
        when(movements.existsByStoreId(2L)).thenReturn(true);
    }

    @Test
    @DisplayName("Extra A: P1 on count #5 and P2 on count #7 -> MSG230 names only P1 and #5")
    void multiCountMsg230NamesFirstCountOnly() {
        when(countSheets.partsInScope(eq(2L), any(), any(), any(), anyList())).thenReturn(List.of(P1, P2));
        when(lines.findPartsOnCounts(eq(2L), any(), any()))
                .thenReturn(List.of(new Object[] {P1, 5L}, new Object[] {P2, 7L}));

        BusinessException refused = catchThrowableOfType(BusinessException.class,
                () -> service.create(bmStore2, new StockCountCreateRequest(CountType.CYCLE, TODAY, ScopeType.WHOLE,
                        null, null, null, null)));
        assertThat(refused.getCode()).isEqualTo("MSG230");
        assertThat(refused.getArgs()).containsExactly("P1", "#5");
        verify(counts, never()).save(any());
    }

    @Test
    @DisplayName("Extra A: area \"Ke Z\" is not in store 2 -> MSG02")
    void unknownAreaRefused() {
        assertBusiness(() -> service.create(bmStore2, new StockCountCreateRequest(CountType.CYCLE, TODAY,
                        ScopeType.AREA, "Ke Z", null, null, null)),
                HttpStatus.BAD_REQUEST, "MSG02");
        verify(counts, never()).save(any());
    }

    @Test
    @DisplayName("Extra B: PRODUCTS scope with no product -> MSG02")
    void emptyProductsScopeRefused() {
        assertBusiness(() -> service.create(bmStore2, new StockCountCreateRequest(CountType.CYCLE, TODAY,
                        ScopeType.PRODUCTS, null, null, null, null)),
                HttpStatus.BAD_REQUEST, "MSG02");
        verify(counts, never()).save(any());
    }

    @Test
    @DisplayName("Extra A: request 3 belongs to store 3 -> MSG05")
    void otherStoreRequestForbidden() {
        countRequest(3, 3, ScopeType.WHOLE, List.of());
        assertBusiness(() -> service.create(bmStore2, new StockCountCreateRequest(CountType.CYCLE, TODAY,
                        ScopeType.WHOLE, null, null, null, 3L)),
                HttpStatus.FORBIDDEN, "MSG05");
        verify(counts, never()).save(any());
    }
}
