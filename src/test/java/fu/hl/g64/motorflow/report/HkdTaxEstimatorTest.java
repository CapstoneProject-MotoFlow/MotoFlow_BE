package fu.hl.g64.motorflow.report;

import fu.hl.g64.motorflow.report.dto.EstimatedTaxReport.Quarter;
import fu.hl.g64.motorflow.report.dto.EstimatedTaxReport.StoreFigures;
import fu.hl.g64.motorflow.report.dto.EstimatedTaxReport.Threshold;
import fu.hl.g64.motorflow.report.dto.EstimatedTaxReport.ThresholdKind;
import fu.hl.g64.motorflow.report.helper.HkdTaxEstimator;
import fu.hl.g64.motorflow.report.helper.HkdTaxEstimator.Estimate;
import fu.hl.g64.motorflow.report.helper.HkdTaxEstimator.TaxDay;
import fu.hl.g64.motorflow.tax.helper.HouseholdTaxRules;
import fu.hl.g64.motorflow.tax.helper.HouseholdTaxRules.PitBand;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HKD item 7: the estimator on its own, with the 2026 rules (exempt up to 1 billion; PIT 15% above 1 billion, 17% above
 * 3 billion, 20% above 50 billion; monthly filing above 50 billion). Amounts in đồng, written in millions (M).
 */
class HkdTaxEstimatorTest {

    private static final long M = 1_000_000;
    private static final HouseholdTaxRules RULES = new HouseholdTaxRules(LocalDate.of(2026, 1, 1), BigDecimal.ONE,
            new BigDecimal("0.5"), 1_000 * M, 50_000 * M, List.of(new PitBand(1_000 * M, new BigDecimal("15")),
            new PitBand(3_000 * M, new BigDecimal("17")), new PitBand(50_000 * M, new BigDecimal("20"))));
    private static final Function<LocalDate, BigDecimal> HALF_PERCENT = day -> new BigDecimal("0.5");
    private static final LocalDate YEAR_END = LocalDate.of(2026, 12, 31);
    private static final Map<Long, String> NAMES = Map.of(1L, "Long Biên", 2L, "Gia Lâm");

    @Test
    void aYearWithinTheExemptLimitOwesNothing() {
        Estimate estimate = estimate(List.of(sale(1, "2026-02-15", 200 * M), sale(1, "2026-05-15", 200 * M),
                sale(1, "2026-08-15", 200 * M), sale(1, "2026-11-15", 200 * M)), HALF_PERCENT, YEAR_END);

        assertThat(estimate.quarters()).extracting(Quarter::vat).containsExactly(0L, 0L, 0L, 0L);
        assertThat(estimate.quarters()).extracting(Quarter::pitPrepay).containsExactly(0L, 0L, 0L, 0L);
        assertThat(estimate.quarters()).extracting(Quarter::revenue).containsOnly(200 * M);
        assertThat(estimate.total().revenue()).isEqualTo(800 * M);
        assertThat(estimate.total().pitRate()).isNull();
        assertThat(estimate.total().pitEstimate()).isZero();
        assertThat(estimate.total().toSettle()).isZero();
    }

    /** The example of the tax plan: 600, 600 (+ 10 of deposit kept), 1,200, 1,200; cost of goods 80%. */
    @Test
    void theExampleOfTheTaxPlan() {
        Estimate estimate = estimate(example(true), HALF_PERCENT, YEAR_END);

        assertThat(estimate.quarters()).extracting(Quarter::vat).containsExactly(0L, 12 * M, 12 * M, 12 * M);
        assertThat(estimate.quarters()).extracting(Quarter::pitPrepay).containsExactly(0L, M, 6 * M, 6 * M);
        assertThat(estimate.quarters()).extracting(Quarter::cumulativeRevenue)
                .containsExactly(600 * M, 1_200 * M, 2_400 * M, 3_600 * M);
        assertThat(estimate.quarters()).extracting(Quarter::started).containsOnly(true);
        var total = estimate.total();
        assertThat(total.revenue()).isEqualTo(3_600 * M);
        assertThat(total.vat()).isEqualTo(36 * M);
        assertThat(total.pitPrepay()).isEqualTo(13 * M);
        assertThat(total.cost()).isEqualTo(2_880 * M);
        assertThat(total.depositsForfeited()).isEqualTo(10 * M);
        assertThat(total.estimatedIncome()).isEqualTo(730 * M);
        assertThat(total.pitRate()).isEqualByComparingTo("17");
        assertThat(total.pitEstimate()).isEqualTo(124_100_000);
        assertThat(total.toSettle()).isEqualTo(111_100_000);
    }

    @Test
    void passingTheLimitInTheFirstQuarterTaxesTheWholeQuarter() {
        Estimate estimate = estimate(List.of(sale(1, "2026-01-10", 600 * M), sale(1, "2026-03-20", 500 * M)),
                HALF_PERCENT, YEAR_END);

        assertThat(estimate.quarters().getFirst().vat()).isEqualTo(11 * M);
        assertThat(estimate.quarters().getFirst().pitPrepay()).isEqualTo(500_000);
    }

    @Test
    void aNewProvisionalRateCountsFromItsDay() {
        Function<LocalDate, BigDecimal> fromJuly = day -> day.isBefore(LocalDate.of(2026, 7, 1))
                ? new BigDecimal("0.5") : new BigDecimal("0.6");
        Estimate estimate = estimate(example(true), fromJuly, YEAR_END);

        assertThat(estimate.quarters()).extracting(Quarter::pitPrepay)
                .containsExactly(0L, M, 7_200_000L, 7_200_000L);
    }

    @Test
    void aNegativeDayBelowTheLimitGivesBackWhatWasCounted() {
        TaxDay correction = new TaxDay(1, LocalDate.parse("2026-03-02"), 0, -200 * M, 0, -2 * M, 0, 0, 0, 0);
        Estimate estimate = estimate(List.of(sale(1, "2026-03-01", 1_100 * M), correction,
                sale(1, "2026-03-03", 300 * M)), HALF_PERCENT, YEAR_END);

        // C: 1,100 → 900 → 1,200; prepaid 0.5 − 0.5 + 1 = 200 × 0.5%.
        assertThat(estimate.total().pitPrepay()).isEqualTo(M);
        assertThat(estimate.total().vat()).isEqualTo(12 * M);
        assertThat(estimate.total().revenue()).isEqualTo(1_200 * M);
    }

    @Test
    void thePitBandFollowsTheRevenueAtTheDayOfTheEstimate() {
        Estimate september = estimate(example(false), HALF_PERCENT, LocalDate.of(2026, 9, 30));
        assertThat(september.total().revenue()).isEqualTo(2_400 * M);
        assertThat(september.total().pitRate()).isEqualByComparingTo("15");
        assertThat(september.quarters().get(3).started()).isFalse();
        assertThat(september.quarters().get(3).revenue()).isZero();
        assertThat(september.quarters().get(3).vat()).isZero();

        assertThat(estimate(example(false), HALF_PERCENT, YEAR_END).total().pitRate()).isEqualByComparingTo("17");
        // A band starts above its amount: exactly 3 billion is still 15%, one đồng more is 17%.
        Estimate atLimit = estimate(List.of(sale(1, "2026-06-01", 3_000 * M)), HALF_PERCENT, YEAR_END);
        assertThat(atLimit.total().pitRate()).isEqualByComparingTo("15");
        Estimate above = estimate(List.of(sale(1, "2026-06-01", 3_000 * M + 1)), HALF_PERCENT, YEAR_END);
        assertThat(above.total().pitRate()).isEqualByComparingTo("17");
    }

    @Test
    void exactlyTheExemptLimitOwesNothing() {
        Estimate estimate = estimate(List.of(sale(1, "2026-06-01", 1_000 * M)), HALF_PERCENT, YEAR_END);

        assertThat(estimate.total().vat()).isZero();
        assertThat(estimate.total().pitPrepay()).isZero();
        assertThat(estimate.total().pitRate()).isNull();
        assertThat(estimate.total().pitEstimate()).isZero();
        assertThat(estimate.thresholds().getFirst().crossedOn()).isNull();
    }

    /** Rules Admin saved with other amounts: the limits and bands come from the set, not from the law of 2026. */
    @Test
    void theLimitsAndBandsAreThoseOfTheSet() {
        HouseholdTaxRules other = new HouseholdTaxRules(LocalDate.of(2026, 10, 1), BigDecimal.ONE,
                new BigDecimal("0.5"), 2_000 * M, 40_000 * M, List.of(new PitBand(2_000 * M, new BigDecimal("10")),
                new PitBand(5_000 * M, new BigDecimal("12"))));
        List<TaxDay> days = List.of(sale(1, "2026-02-15", 1_500 * M), sale(1, "2026-08-15", 1_000 * M));

        Estimate estimate = HkdTaxEstimator.estimate(days, HALF_PERCENT, other, YEAR_END, NAMES);

        // Under 2 billion until August: the third quarter takes the VAT of the first.
        assertThat(estimate.quarters()).extracting(Quarter::vat).containsExactly(0L, 0L, 25 * M, 0L);
        assertThat(estimate.total().pitPrepay()).isEqualTo(500 * M / 200);
        assertThat(estimate.total().pitRate()).isEqualByComparingTo("10");
        assertThat(estimate.thresholds()).extracting(Threshold::amount)
                .containsExactly(2_000 * M, 5_000 * M, 40_000 * M);
        assertThat(estimate.thresholds()).extracting(Threshold::kinds).containsExactly(
                List.of(ThresholdKind.VAT_EXEMPT), List.of(ThresholdKind.PIT_BAND),
                List.of(ThresholdKind.MONTHLY_FILING));
        assertThat(estimate.thresholds()).extracting(Threshold::crossedOn)
                .containsExactly(LocalDate.of(2026, 8, 15), null, null);
    }

    @Test
    void aLossOwesNoYearlyPitButStillPaysAhead() {
        TaxDay loss = new TaxDay(1, LocalDate.parse("2026-04-01"), 1_200 * M, 0, 12 * M, 0, 1_500 * M, 0, 0, 0);
        Estimate estimate = estimate(List.of(loss), HALF_PERCENT, YEAR_END);

        assertThat(estimate.total().estimatedIncome()).isEqualTo(-300 * M);
        assertThat(estimate.total().pitEstimate()).isZero();
        assertThat(estimate.total().pitPrepay()).isEqualTo(M);
        assertThat(estimate.total().toSettle()).isEqualTo(-M);
    }

    @Test
    void aDepositKeptAddsToIncomeNotToVat() {
        Estimate with = estimate(example(true), HALF_PERCENT, YEAR_END);
        Estimate without = estimate(example(false), HALF_PERCENT, YEAR_END);

        assertThat(with.total().vat()).isEqualTo(without.total().vat());
        assertThat(with.total().revenue()).isEqualTo(without.total().revenue());
        assertThat(with.total().pitEstimate() - without.total().pitEstimate()).isEqualTo(1_700_000);
    }

    @Test
    void aSmallStoreOwesVatOnceTheHouseholdPassesTheLimit() {
        Estimate estimate = estimate(List.of(sale(1, "2026-02-01", 900 * M), sale(2, "2026-02-02", 300 * M)),
                HALF_PERCENT, YEAR_END);

        Quarter first = estimate.quarters().getFirst();
        assertThat(first.stores()).extracting(StoreFigures::storeName).containsExactly("Gia Lâm", "Long Biên");
        assertThat(first.stores()).extracting(StoreFigures::vat).containsExactly(3 * M, 9 * M);
        assertThat(first.stores()).extracting(StoreFigures::revenue).containsExactly(300 * M, 900 * M);
        assertThat(first.stores().stream().mapToLong(StoreFigures::vat).sum()).isEqualTo(first.vat());
        // Later quarters list the same stores, with nothing.
        assertThat(estimate.quarters().get(1).stores()).extracting(StoreFigures::vat).containsExactly(0L, 0L);
    }

    @Test
    void theQuartersAddUpToTheYearDespiteRounding() {
        // 333 đ over the limit each quarter at 0.5%: 1.665 đ, cumulated 1.665, 3.33, 4.995, 6.66.
        Estimate estimate = estimate(List.of(sale(1, "2026-02-01", 1_000 * M + 333), sale(1, "2026-05-01", 333),
                sale(1, "2026-08-01", 333), sale(1, "2026-11-01", 333)), HALF_PERCENT, YEAR_END);

        assertThat(estimate.quarters()).extracting(Quarter::pitPrepay).containsExactly(2L, 1L, 2L, 2L);
        assertThat(estimate.total().pitPrepay()).isEqualTo(7);
    }

    @Test
    void thresholdsSayWhenTheyWerePassed() {
        List<TaxDay> days = new ArrayList<>(List.of(sale(1, "2026-02-15", 600 * M), sale(1, "2026-04-10", 600 * M),
                sale(1, "2026-08-05", 2_000 * M)));
        days.add(new TaxDay(2, LocalDate.parse("2026-08-06"), 5 * M, 0, 0, 0, 0, 0, 0, 2));
        Estimate estimate = estimate(days, HALF_PERCENT, YEAR_END);

        assertThat(estimate.thresholds()).extracting(Threshold::amount)
                .containsExactly(1_000 * M, 3_000 * M, 50_000 * M);
        assertThat(estimate.thresholds()).extracting(Threshold::crossedOn)
                .containsExactly(LocalDate.of(2026, 4, 10), LocalDate.of(2026, 8, 5), null);
        assertThat(estimate.thresholds()).extracting(Threshold::kinds).containsExactly(
                List.of(ThresholdKind.VAT_EXEMPT), List.of(ThresholdKind.PIT_BAND),
                List.of(ThresholdKind.PIT_BAND, ThresholdKind.MONTHLY_FILING));
        assertThat(estimate.ordersWithoutVat()).isEqualTo(2);
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private static Estimate estimate(List<TaxDay> days, Function<LocalDate, BigDecimal> rate, LocalDate asOf) {
        return HkdTaxEstimator.estimate(days, rate, RULES, asOf, NAMES);
    }

    /** A sale of the day with VAT at 1% (rounded down) and its goods at 80% of the price. */
    private static TaxDay sale(long store, String day, long revenue) {
        return new TaxDay(store, LocalDate.parse(day), revenue, 0, revenue / 100, 0, revenue / 10 * 8, 0, 0, 0);
    }

    /** 600, 600, 1,200, 1,200 by quarter; with 10 of deposit kept in the second quarter if asked. */
    private static List<TaxDay> example(boolean withDeposit) {
        List<TaxDay> days = new ArrayList<>(List.of(sale(1, "2026-02-15", 600 * M), sale(1, "2026-05-15", 600 * M),
                sale(1, "2026-08-15", 1_200 * M), sale(1, "2026-11-15", 1_200 * M)));
        if (withDeposit) {
            days.add(new TaxDay(1, LocalDate.parse("2026-05-20"), 0, 0, 0, 0, 0, 0, 10 * M, 0));
        }
        return days;
    }
}
