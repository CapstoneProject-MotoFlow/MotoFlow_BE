package fu.hl.g64.motorflow.stockcount.unit;

import fu.hl.g64.motorflow.inventory.dto.LotAdjustPosting;
import fu.hl.g64.motorflow.inventory.dto.NewLotPosting;
import fu.hl.g64.motorflow.inventory.entity.StockCount;
import fu.hl.g64.motorflow.inventory.entity.StockCountLine;
import fu.hl.g64.motorflow.inventory.entity.enums.CountType;
import fu.hl.g64.motorflow.inventory.entity.enums.InventoryPeriodStatus;
import fu.hl.g64.motorflow.inventory.entity.enums.LotSourceType;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.inventory.entity.enums.ScopeType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockCountStatus;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.inventory.repository.LotBalanceRepository.CountedLot;
import fu.hl.g64.motorflow.stockcount.dto.StockCountApproveRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Report 5.1, sheet StockCount.approve: StockCountServiceImpl.approve(user, id, request), UTCID01-11.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class StockCountApproveUnitTest extends StockCountSheetUnitTestBase {

    private static final LocalDate COUNT_DATE = LocalDate.of(2026, 11, 20);
    private static final LocalDate EXPIRY_3 = LocalDate.of(2027, 6, 1);
    private static final LocalDate EXPIRY_4 = LocalDate.of(2027, 9, 1);

    private StockCount count1;
    private final List<CountedLot> heldLots = new ArrayList<>();

    @BeforeEach
    void approveData() {
        count1 = registerCount(1L, StockCount.create(2L, 11L, null, CountType.CYCLE, COUNT_DATE, ScopeType.WHOLE,
                null, null, 21L, NOW.minusDays(5)));
        count1.startCounting(NOW.minusDays(4));
        count1.confirm(21L, true, NOW.minusDays(1));

        heldLots.clear();
        heldLots.add(countedLot(P1, 1L, null, 6, 0));
        heldLots.add(countedLot(P1, 2L, null, 4, 0));
        heldLots.add(countedLot(P2, 4L, EXPIRY_4, 5, 0));
        when(lotBalances.findCountedLots(eq(2L), anyCollection())).thenAnswer(inv -> heldLots);
    }

    private void addCountedLine(long countId, long lineId, long productId, Long lotId, LocalDate expiry,
                                  int book, int bookDamaged, int countedQty, int damaged) {
        StockCountLine l = line(lineId, countId, productId, lotId, expiry, book, bookDamaged);
        l.record(countedQty, damaged, 23L, NOW.minusDays(2));
        l.explain("Lệch kiểm kê");
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static <T> ArgumentCaptor<List<T>> listCaptor() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(List.class);
    }

    private void assertNotApproved(StockCount target) {
        assertThat(target.getStatus()).isNotEqualTo(StockCountStatus.COMPLETED);
        verify(notifications, never()).notifyStoreManagers(anyLong(), anyString(), anyString(), anyString(),
                anyLong());
        verify(posting, never()).adjustLotsAll(any());
        verify(posting, never()).receiveNewLotsAll(any());
    }

    @Test
    @DisplayName("UTCID01 N: P1 short 2 -> lot 1 AVAILABLE -2 at 2026-11-20 23:59:59, period 11, BM notified")
    void utcid01_shortageTakenFromFirstLotAndNotifiesBm() {
        addCountedLine(1L, 11L, P1, null, null, 10, 0, 8, 0);

        assertThat(service.approve(owner, 1L, new StockCountApproveRequest("Đồng ý"))).isSameAs(detail);

        assertThat(count1.getStatus()).isEqualTo(StockCountStatus.COMPLETED);
        assertThat(count1.getDecisionReason()).isEqualTo("Đồng ý");
        ArgumentCaptor<List<LotAdjustPosting>> cap = listCaptor();
        verify(posting).adjustLotsAll(cap.capture());
        assertThat(cap.getValue()).singleElement().satisfies(move -> {
            assertThat(move.lotId()).isEqualTo(1L);
            assertThat(move.status()).isEqualTo(StockStatus.AVAILABLE);
            assertThat(move.quantityChange()).isEqualTo(-2);
            assertThat(move.movementType()).isEqualTo(MovementType.COUNT_ADJUSTMENT);
            assertThat(move.periodId()).isEqualTo(11L);
            assertThat(move.occurredAt()).isEqualTo(COUNT_DATE.atTime(23, 59, 59));
        });
        verify(notifications).notifyStoreManagers(eq(2L), eq("STOCK_COUNT_APPROVED"), anyString(),
                eq("STOCK_COUNT"), eq(1L));
    }

    @Test
    @DisplayName("UTCID02 N: P2 lot 4 damaged +1 -> lot 4 moves 1 AVAILABLE -> DAMAGED")
    void utcid02_damagedIncreaseMovesFromAvailableToDamaged() {
        addCountedLine(1L, 13L, P2, 4L, EXPIRY_4, 5, 0, 5, 1);

        service.approve(owner, 1L, new StockCountApproveRequest(null));

        assertThat(count1.getStatus()).isEqualTo(StockCountStatus.COMPLETED);
        ArgumentCaptor<List<LotAdjustPosting>> cap = listCaptor();
        verify(posting).adjustLotsAll(cap.capture());
        assertThat(cap.getValue())
                .extracting(LotAdjustPosting::lotId, LotAdjustPosting::status, LotAdjustPosting::quantityChange)
                .containsExactly(
                        tuple(4L, StockStatus.AVAILABLE, -1),
                        tuple(4L, StockStatus.DAMAGED, 1));
    }

    @Test
    @DisplayName("UTCID03 N: P1 surplus +2 -> new COUNT_SURPLUS lot AVAILABLE 2 at moving avg cost 70,000")
    void utcid03_surplusCreatesNewLotAtMovingAvgCost() {
        with(parts.get(P1), "movingAvgCost", new BigDecimal("70000"));
        addCountedLine(1L, 11L, P1, null, null, 10, 0, 12, 0);

        service.approve(owner, 1L, new StockCountApproveRequest(null));

        assertThat(count1.getStatus()).isEqualTo(StockCountStatus.COMPLETED);
        ArgumentCaptor<List<NewLotPosting>> cap = listCaptor();
        verify(posting).receiveNewLotsAll(cap.capture());
        assertThat(cap.getValue()).singleElement().satisfies(lot -> {
            assertThat(lot.productId()).isEqualTo(P1);
            assertThat(lot.sourceType()).isEqualTo(LotSourceType.COUNT_SURPLUS);
            assertThat(lot.purchaseUnitPrice()).isEqualTo(70_000L);
            assertThat(lot.quantities()).isEqualTo(Map.of(StockStatus.AVAILABLE, 2));
        });
        verify(posting, never()).adjustLotsAll(any());
    }

    @Test
    @DisplayName("UTCID04 B: P1 short 6 (counted 4 of 10) -> 6 taken from lot 1, lot 2 unchanged")
    void utcid04_shortageExactFirstLotLeavesSecondLotUntouched() {
        addCountedLine(1L, 11L, P1, null, null, 10, 0, 4, 0);

        service.approve(owner, 1L, new StockCountApproveRequest(null));

        assertThat(count1.getStatus()).isEqualTo(StockCountStatus.COMPLETED);
        ArgumentCaptor<List<LotAdjustPosting>> cap = listCaptor();
        verify(posting).adjustLotsAll(cap.capture());
        assertThat(cap.getValue()).singleElement().satisfies(move -> {
            assertThat(move.lotId()).isEqualTo(1L);
            assertThat(move.status()).isEqualTo(StockStatus.AVAILABLE);
            assertThat(move.quantityChange()).isEqualTo(-6);
        });
    }

    @Test
    @DisplayName("UTCID05 B: P2 lot 3 short 2, lot 3 holds AVAILABLE 1 -> 409 MSG241")
    void utcid05_insufficientAvailableForWriteOffRefused() {
        heldLots.add(countedLot(P2, 3L, EXPIRY_3, 1, 0));
        addCountedLine(1L, 12L, P2, 3L, EXPIRY_3, 3, 0, 1, 0);

        assertBusiness(() -> service.approve(owner, 1L, new StockCountApproveRequest(null)),
                HttpStatus.CONFLICT, "MSG241");
        assertNotApproved(count1);
    }

    @Test
    @DisplayName("UTCID06 B: P2 lot 4 book damaged 2 -> counted 3 damaged 0 (-2), lot 4 DAMAGED 1 -> 409 MSG267")
    void utcid06_insufficientDamagedForWriteOffRefused() {
        heldLots.clear();
        heldLots.add(countedLot(P2, 4L, EXPIRY_4, 5, 1));
        addCountedLine(1L, 13L, P2, 4L, EXPIRY_4, 5, 2, 3, 0);

        assertBusiness(() -> service.approve(owner, 1L, new StockCountApproveRequest(null)),
                HttpStatus.CONFLICT, "MSG267");
        assertNotApproved(count1);
    }

    @Test
    @DisplayName("UTCID07 N: OPENING count 2 at store 4 -> OPENING_BALANCE posted, store 4 BM notified")
    void utcid07_openingCountPostsOpeningBalanceAndNotifiesBm() {
        StockCount opening2 = registerCount(2L, StockCount.create(4L, null, null, CountType.OPENING, COUNT_DATE,
                ScopeType.WHOLE, null, null, 41L, NOW.minusDays(5)));
        opening2.startCounting(NOW.minusDays(4));
        opening2.confirm(41L, true, NOW.minusDays(1));
        with(parts.get(P1), "initialUnitCost", 60_000L);
        when(movements.existsByStoreId(4L)).thenReturn(false);

        StockCountLine openingLine = with(StockCountLine.create(2L, P1, null, null), "id", 21L);
        openingLine.record(10, 1, 42L, NOW.minusDays(2));
        linesByCount.put(2L, List.of(openingLine));

        service.approve(owner, 2L, new StockCountApproveRequest(null));

        assertThat(opening2.getStatus()).isEqualTo(StockCountStatus.COMPLETED);
        ArgumentCaptor<List<NewLotPosting>> cap = listCaptor();
        verify(posting).receiveNewLotsAll(cap.capture());
        assertThat(cap.getValue()).singleElement().satisfies(lot -> {
            assertThat(lot.storeId()).isEqualTo(4L);
            assertThat(lot.sourceType()).isEqualTo(LotSourceType.OPENING);
            assertThat(lot.movementType()).isEqualTo(MovementType.OPENING_BALANCE);
            assertThat(lot.purchaseUnitPrice()).isEqualTo(60_000L);
            assertThat(lot.quantities()).containsEntry(StockStatus.AVAILABLE, 9).containsEntry(StockStatus.DAMAGED, 1);
            assertThat(lot.periodId()).isEqualTo(11L);
            assertThat(lot.occurredAt()).isEqualTo(COUNT_DATE.atTime(23, 59, 59));
        });
        verify(notifications).notifyStoreManagers(eq(4L), eq("STOCK_COUNT_APPROVED"), contains("đầu kỳ"),
                eq("STOCK_COUNT"), eq(2L));
    }

    @Test
    @DisplayName("UTCID08 A: period 11 CLOSED -> 409 MSG232")
    void utcid08_closedPeriodRefused() {
        periodStatus.put(11L, InventoryPeriodStatus.CLOSED);
        addCountedLine(1L, 11L, P1, null, null, 10, 0, 8, 0);

        assertBusiness(() -> service.approve(owner, 1L, new StockCountApproveRequest(null)),
                HttpStatus.CONFLICT, "MSG232");
        assertNotApproved(count1);
    }

    @Test
    @DisplayName("UTCID09 A: count 1 still COUNTING -> 409 MSG235")
    void utcid09_countingStatusRefused() {
        count1 = registerCount(1L, StockCount.create(2L, 11L, null, CountType.CYCLE, COUNT_DATE, ScopeType.WHOLE,
                null, null, 21L, NOW));
        count1.startCounting(NOW);

        assertBusiness(() -> service.approve(owner, 1L, new StockCountApproveRequest(null)),
                HttpStatus.CONFLICT, "MSG235");
        assertNotApproved(count1);
    }

    @Test
    @DisplayName("UTCID10 A: bm.cg tries to approve -> 403 MSG05")
    void utcid10_branchManagerForbidden() {
        addCountedLine(1L, 11L, P1, null, null, 10, 0, 8, 0);

        assertBusiness(() -> service.approve(bmCg, 1L, new StockCountApproveRequest(null)),
                HttpStatus.FORBIDDEN, "MSG05");
        assertNotApproved(count1);
    }

    @Test
    @DisplayName("UTCID11 A: count 99999 not found -> 404 MSG245")
    void utcid11_unknownCountNotFound() {
        assertBusiness(() -> service.approve(owner, 99999L, new StockCountApproveRequest(null)),
                HttpStatus.NOT_FOUND, "MSG245");
    }
}
