package fu.hl.g64.motorflow.stockcount.unit;

import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.inventory.entity.StockCount;
import fu.hl.g64.motorflow.inventory.entity.StockCountLine;
import fu.hl.g64.motorflow.inventory.entity.StockCountRequest;
import fu.hl.g64.motorflow.inventory.entity.enums.CountType;
import fu.hl.g64.motorflow.inventory.entity.enums.ScopeType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockCountRequestStatus;
import fu.hl.g64.motorflow.inventory.entity.enums.StockCountStatus;
import fu.hl.g64.motorflow.stockcount.dto.StockCountCreateRequest;
import fu.hl.g64.motorflow.stockcount.dto.StockCountDetailResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.util.List;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Report 5.1, sheet StockCount.create: StockCountServiceImpl.create(user, request), UTCID01-23.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class StockCountCreateUnitTest extends StockCountSheetUnitTestBase {

    private static final LocalDate COUNT_TODAY = LocalDate.of(2026, 11, 27);
    private static final LocalDate END_OF_MONTH = LocalDate.of(2026, 11, 30);
    private static final LocalDate NEXT_MONTH = LocalDate.of(2026, 12, 1);
    private static final LocalDate CLOSED_MONTH = LocalDate.of(2026, 10, 15);

    @BeforeEach
    void createData() {
        when(countSheets.partsInScope(eq(2L), any(), any(), any(), anyList())).thenReturn(List.of(P1, P2));
        when(lines.findPartsOnCounts(eq(2L), any(), any())).thenReturn(List.of());
        when(counts.existsByStoreIdAndCountTypeAndStatusIn(eq(2L), eq(CountType.OPENING), any())).thenReturn(false);
        when(counts.existsByStoreIdAndStatusIn(eq(4L), any())).thenReturn(false);
        when(movements.existsByStoreId(2L)).thenReturn(true);
        when(movements.existsByStoreId(4L)).thenReturn(false);
        when(counts.save(any())).thenAnswer(inv -> withId(inv.<StockCount>getArgument(0), 1L));
        when(countSheets.buildLines(any(), anyList())).thenAnswer(inv -> {
            StockCount count = inv.getArgument(0);
            Long category = count.getPartCategoryId();
            if (category != null && category == 3L) {
                return List.of();
            }
            return List.of(StockCountLine.create(1L, P1, null, null));
        });
    }

    private static StockCountCreateRequest body(CountType type, LocalDate date, ScopeType scope, String note,
                                                Long categoryId, List<Long> productIds, Long requestId) {
        return new StockCountCreateRequest(type, date, scope, note, productIds, categoryId, requestId);
    }

    private static StockCountCreateRequest cycle(ScopeType scope, String note, Long categoryId,
                                                 List<Long> productIds) {
        return body(CountType.CYCLE, COUNT_TODAY, scope, note, categoryId, productIds, null);
    }

    private static StockCountCreateRequest whole() {
        return cycle(ScopeType.WHOLE, null, null, null);
    }

    private StockCount assertCreated(StockCountDetailResponse result, List<Long> expectedProductIds) {
        assertThat(result).isSameAs(detail);
        ArgumentCaptor<StockCount> saved = ArgumentCaptor.forClass(StockCount.class);
        verify(counts).save(saved.capture());
        StockCount count = saved.getValue();
        assertThat(count.getStatus()).isEqualTo(StockCountStatus.DRAFT);
        assertThat(count.getStoreId()).isEqualTo(2L);
        assertThat(count.getInventoryPeriodId()).isEqualTo(11L);
        assertThat(count.getCreatedBy()).isEqualTo(21L);
        verify(countSheets).buildLines(count, expectedProductIds);
        return count;
    }

    private void assertNotCreated() {
        verify(counts, never()).save(any());
    }

    @Test
    @DisplayName("UTCID01 N: bm.cg creates CYCLE WHOLE -> DRAFT at store 2, buildLines invoked")
    void utcid01_wholeCycleCountCreated() {
        StockCount count = assertCreated(service.create(bmCg, whole()), List.of());
        assertThat(count.getScopeType()).isEqualTo(ScopeType.WHOLE);
        assertThat(count.getStockCountRequestId()).isNull();
    }

    @Test
    @DisplayName("UTCID02 N: bm.cg creates CYCLE PRODUCTS [1] -> DRAFT, buildLines receives [1]")
    void utcid02_productsScopeCycleCountCreated() {
        StockCount count = assertCreated(service.create(bmCg, cycle(ScopeType.PRODUCTS, null, null, List.of(P1))),
                List.of(P1));
        assertThat(count.getScopeType()).isEqualTo(ScopeType.PRODUCTS);
    }

    @Test
    @DisplayName("UTCID03 N: bm.cg creates CYCLE CATEGORY 1 -> DRAFT, partCategoryId=1, buildLines invoked")
    void utcid03_categoryScopeCycleCountCreated() {
        StockCount count = assertCreated(service.create(bmCg, cycle(ScopeType.CATEGORY, null, 1L, null)), List.of());
        assertThat(count.getPartCategoryId()).isEqualTo(1L);
    }

    @Test
    @DisplayName("UTCID04 N: bm.cg creates CYCLE AREA \"Kệ A\" -> DRAFT, scopeNote=\"Kệ A\", buildLines invoked")
    void utcid04_areaScopeCycleCountCreated() {
        StockCount count = assertCreated(service.create(bmCg, cycle(ScopeType.AREA, "Kệ A", null, null)), List.of());
        assertThat(count.getScopeNote()).isEqualTo("Kệ A");
    }

    @Test
    @DisplayName("UTCID05 N: bm.cg answers SCR-1 (PRODUCTS [1]) -> request becomes DONE, count linked")
    void utcid05_answersPendingRequestAndMarksDone() {
        StockCountRequest req1 = countRequest(1L, 2L, ScopeType.PRODUCTS, List.of(P1));

        StockCount count = assertCreated(
                service.create(bmCg, body(CountType.CYCLE, COUNT_TODAY, ScopeType.PRODUCTS, null, null, List.of(P1),
                        1L)),
                List.of(P1));
        assertThat(count.getStockCountRequestId()).isEqualTo(1L);
        assertThat(req1.getStatus()).isEqualTo(StockCountRequestStatus.DONE);
    }

    @Test
    @DisplayName("UTCID06 B: countDate 2026-11-30 (month end) -> DRAFT")
    void utcid06_endOfMonthDateAllowed() {
        StockCount count = assertCreated(
                service.create(bmCg, body(CountType.CYCLE, END_OF_MONTH, ScopeType.WHOLE, null, null, null, null)),
                List.of());
        assertThat(count.getCountDate()).isEqualTo(END_OF_MONTH);
    }

    @Test
    @DisplayName("UTCID07 B: countDate 2026-12-01 (next month) -> 409 MSG232")
    void utcid07_nextMonthDateRefused() {
        assertBusiness(() -> service.create(bmCg,
                        body(CountType.CYCLE, NEXT_MONTH, ScopeType.WHOLE, null, null, null, null)),
                HttpStatus.CONFLICT, "MSG232");
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID08 A: countDate 2026-10-15 (closed period) -> 409 MSG232")
    void utcid08_closedPeriodDateRefused() {
        assertBusiness(() -> service.create(bmCg,
                        body(CountType.CYCLE, CLOSED_MONTH, ScopeType.WHOLE, null, null, null, null)),
                HttpStatus.CONFLICT, "MSG232");
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID09 A: Owner creates stock count -> 403 MSG05")
    void utcid09_ownerForbidden() {
        assertBusiness(() -> service.create(owner, whole()), HttpStatus.FORBIDDEN, "MSG05");
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID10 A: Staff creates stock count -> 403 MSG05")
    void utcid10_staffForbidden() {
        assertBusiness(() -> service.create(nvCg1, whole()), HttpStatus.FORBIDDEN, "MSG05");
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID11 A: P1 already on unfinished count #9 -> 409 MSG230")
    void utcid11_partAlreadyOnUnfinishedCountRefused() {
        when(countSheets.partsInScope(eq(2L), any(), any(), any(), anyList())).thenReturn(List.of(P1));
        when(lines.findPartsOnCounts(eq(2L), any(), any())).thenReturn(List.<Object[]>of(new Object[] {P1, 9L}));

        BusinessException ex = catchThrowableOfType(BusinessException.class,
                () -> service.create(bmCg, cycle(ScopeType.PRODUCTS, null, null, List.of(P1))));
        assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(ex.getCode()).isEqualTo("MSG230");
        assertThat(ex.getArgs()).containsExactly("P1", "#9");
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID12 A: unfinished OPENING count exists -> 409 MSG304")
    void utcid12_unfinishedOpeningCountBlocksCycleCount() {
        when(counts.existsByStoreIdAndCountTypeAndStatusIn(eq(2L), eq(CountType.OPENING), any())).thenReturn(true);

        assertBusiness(() -> service.create(bmCg, whole()), HttpStatus.CONFLICT, "MSG304");
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID13 A: request 1 PRODUCTS [1], body sends PRODUCTS [2] -> 409 MSG234")
    void utcid13_mismatchedScopeAgainstRequestRefused() {
        StockCountRequest req1 = countRequest(1L, 2L, ScopeType.PRODUCTS, List.of(P1));

        assertBusiness(() -> service.create(bmCg,
                        body(CountType.CYCLE, COUNT_TODAY, ScopeType.PRODUCTS, null, null, List.of(P2), 1L)),
                HttpStatus.CONFLICT, "MSG234");
        assertThat(req1.isPending()).isTrue();
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID14 A: request 1 is DONE -> 409 MSG233")
    void utcid14_nonPendingRequestRefused() {
        countRequest(1L, 2L, ScopeType.PRODUCTS, List.of(P1)).markDone();

        assertBusiness(() -> service.create(bmCg,
                        body(CountType.CYCLE, COUNT_TODAY, ScopeType.PRODUCTS, null, null, List.of(P1), 1L)),
                HttpStatus.CONFLICT, "MSG233");
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID15 A: request 99999 not found -> 404 MSG246")
    void utcid15_unknownRequestNotFound() {
        assertBusiness(() -> service.create(bmCg,
                        body(CountType.CYCLE, COUNT_TODAY, ScopeType.PRODUCTS, null, null, List.of(P1), 99999L)),
                HttpStatus.NOT_FOUND, "MSG246");
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID16 A: WHOLE scope with productIds [1] -> 400 MSG02")
    void utcid16_wholeScopeWithProductsRefused() {
        assertBusiness(() -> service.create(bmCg, cycle(ScopeType.WHOLE, null, null, List.of(P1))),
                HttpStatus.BAD_REQUEST, "MSG02");
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID17 A: duplicate productIds [1, 1] -> 400 MSG02")
    void utcid17_duplicateProductsRefused() {
        assertBusiness(() -> service.create(bmCg, cycle(ScopeType.PRODUCTS, null, null, List.of(P1, P1))),
                HttpStatus.BAD_REQUEST, "MSG02");
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID18 A: category 2 INACTIVE -> 400 MSG269")
    void utcid18_inactiveCategoryRefused() {
        assertBusiness(() -> service.create(bmCg, cycle(ScopeType.CATEGORY, null, 2L, null)),
                HttpStatus.BAD_REQUEST, "MSG269");
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID19 A: product 999 does not exist -> 400 MSG242")
    void utcid19_unknownProductRefused() {
        assertBusiness(() -> service.create(bmCg, cycle(ScopeType.PRODUCTS, null, null, List.of(999L))),
                HttpStatus.BAD_REQUEST, "MSG242");
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID20 A: category 3 ACTIVE with no stock at store 2 -> 400 MSG268")
    void utcid20_emptyCategoryLinesRefused() {
        assertBusiness(() -> service.create(bmCg, cycle(ScopeType.CATEGORY, null, 3L, null)),
                HttpStatus.BAD_REQUEST, "MSG268");
    }

    @Test
    @DisplayName("UTCID21 N: OPENING count at store 4 (no movements) -> DRAFT, no period and no lines built")
    void utcid21_openingCountAtEmptyStoreCreated() {
        StockCountDetailResponse result = service.create(bmStore4,
                body(CountType.OPENING, COUNT_TODAY, ScopeType.WHOLE, null, null, null, null));

        assertThat(result).isSameAs(detail);
        ArgumentCaptor<StockCount> saved = ArgumentCaptor.forClass(StockCount.class);
        verify(counts).save(saved.capture());
        StockCount opening = saved.getValue();
        assertThat(opening.getCountType()).isEqualTo(CountType.OPENING);
        assertThat(opening.getStoreId()).isEqualTo(4L);
        assertThat(opening.getInventoryPeriodId()).isNull();
        verify(countSheets, never()).buildLines(any(), anyList());
    }

    @Test
    @DisplayName("UTCID22 A: OPENING count at store 2 (already has movements) -> 409 MSG244")
    void utcid22_openingCountWithExistingMovementsRefused() {
        assertBusiness(() -> service.create(bmCg,
                        body(CountType.OPENING, COUNT_TODAY, ScopeType.WHOLE, null, null, null, null)),
                HttpStatus.CONFLICT, "MSG244");
        assertNotCreated();
    }

    @Test
    @DisplayName("UTCID23 A: OPENING count with PRODUCTS scope -> 400 MSG02")
    void utcid23_openingCountNonWholeScopeRefused() {
        assertBusiness(() -> service.create(bmCg,
                        body(CountType.OPENING, COUNT_TODAY, ScopeType.PRODUCTS, null, null, List.of(P1), null)),
                HttpStatus.BAD_REQUEST, "MSG02");
        assertNotCreated();
    }
}
