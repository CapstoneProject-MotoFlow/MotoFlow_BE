package fu.hl.g64.motorflow.report.helper;

import fu.hl.g64.motorflow.report.dto.EstimatedTaxReport.Quarter;
import fu.hl.g64.motorflow.report.dto.EstimatedTaxReport.StoreFigures;
import fu.hl.g64.motorflow.report.dto.EstimatedTaxReport.Threshold;
import fu.hl.g64.motorflow.report.dto.EstimatedTaxReport.ThresholdKind;
import fu.hl.g64.motorflow.report.dto.EstimatedTaxReport.Total;
import fu.hl.g64.motorflow.tax.helper.HouseholdTaxRules;
import fu.hl.g64.motorflow.tax.helper.HouseholdTaxRules.PitBand;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * HKD item 7: the household's estimated tax for one year from the figures of each store and day. Reads nothing;
 * ReportServiceImpl gives it the days ({@code ReportQueries.taxDays}), the provisional PIT rate of each day and the
 * set of tax rules in force on the day of the estimate, whose limits and bands count for the whole year. A limit or
 * band applies to revenue strictly above it ("trên 1 tỷ"). With L the exempt limit and C_d the household's net
 * revenue from 01/01 to the end of day d:
 * <ul>
 *     <li>VAT due up to the end of quarter t is 0 while C at its end is at most L, else the VAT of every day up to
 *     then; a quarter's VAT is that less the quarter before's, so the quarter that passes L takes the earlier
 *     quarters' VAT. A store's VAT follows the same rule with its own VAT, the condition staying on the household's
 *     C.</li>
 *     <li>The provisional PIT of day d is [max(0, C_d − L) − max(0, C_(d−1) − L)] × the rate of day d, kept unrounded;
 *     a quarter's amount is round(sum to its end) − round(sum to the quarter before), so the quarters add up to the
 *     year. A negative day that takes C back under L gives back what was counted, at that day's rate.</li>
 *     <li>Yearly PIT: 0 while C(asOf) ≤ L, else round(max(0, income) × the rate of the highest band C(asOf) is
 *     above), with income = revenue − cost of goods sold + deposits kept.</li>
 * </ul>
 * Amounts are rounded half up to the đồng.
 */
public final class HkdTaxEstimator {

    private HkdTaxEstimator() {
    }

    /** One store on one day, as {@code ReportQueries.taxDays} reads it. */
    public record TaxDay(long storeId, LocalDate day, long revenue, long revenueCorrections, long vat,
                         long vatCorrections, long cost, long correctionCost, long depositsForfeited,
                         long withoutVat) {

        long netRevenue() {
            return revenue + revenueCorrections;
        }

        long netVat() {
            return vat + vatCorrections;
        }
    }

    /** What the report shows, without its rules block. */
    public record Estimate(List<Quarter> quarters, Total total, List<Threshold> thresholds, long ordersWithoutVat) {
    }

    /**
     * The estimate of the year of {@code asOf}, from 01/01 to the end of {@code asOf}; days outside are left out.
     *
     * @param prepayRateOn the provisional PIT rate in force at the end of a day, in percent
     * @param storeNames   the name of each store, for the per-store figures
     */
    public static Estimate estimate(List<TaxDay> days, Function<LocalDate, BigDecimal> prepayRateOn,
                                    HouseholdTaxRules rules, LocalDate asOf, Map<Long, String> storeNames) {
        int year = asOf.getYear();
        long limit = rules.exemptLimit();
        List<TaxDay> inYear = days.stream().filter(d -> d.day().getYear() == year && !d.day().isAfter(asOf))
                .toList();

        TreeMap<LocalDate, Long> revenueByDay = new TreeMap<>();
        inYear.forEach(d -> revenueByDay.merge(d.day(), d.netRevenue(), Long::sum));
        Map<Long, Set<ThresholdKind>> watched = thresholds(rules);
        Map<Long, LocalDate> crossedOn = new HashMap<>();
        // C and the unrounded provisional PIT at the end of each day with figures.
        TreeMap<LocalDate, Long> cumulative = new TreeMap<>();
        TreeMap<LocalDate, BigDecimal> prepaid = new TreeMap<>();
        long revenue = 0;
        BigDecimal prepay = BigDecimal.ZERO;
        for (Map.Entry<LocalDate, Long> day : revenueByDay.entrySet()) {
            long before = revenue;
            revenue += day.getValue();
            long taxable = Math.max(0, revenue - limit) - Math.max(0, before - limit);
            if (taxable != 0) {
                prepay = prepay.add(BigDecimal.valueOf(taxable).multiply(prepayRateOn.apply(day.getKey()))
                        .movePointLeft(2));
            }
            cumulative.put(day.getKey(), revenue);
            prepaid.put(day.getKey(), prepay);
            for (long amount : watched.keySet()) {
                if (revenue > amount) {
                    crossedOn.putIfAbsent(amount, day.getKey());
                }
            }
        }

        List<Long> storeIds = inYear.stream().map(TaxDay::storeId).distinct()
                .sorted(Comparator.comparing((Long id) -> String.valueOf(storeNames.get(id)))
                        .thenComparing(Comparator.naturalOrder()))
                .toList();
        List<Quarter> quarters = new ArrayList<>();
        long vatSoFar = 0;
        long vatDueBefore = 0;
        long prepayDueBefore = 0;
        Map<Long, Long> storeVatSoFar = new HashMap<>();
        Map<Long, Long> storeVatDueBefore = new HashMap<>();
        for (int quarter = 1; quarter <= 4; quarter++) {
            LocalDate start = LocalDate.of(year, quarter * 3 - 2, 1);
            if (start.isAfter(asOf)) {
                quarters.add(new Quarter(quarter, false, 0, 0, 0, 0, storeIds.stream()
                        .map(id -> new StoreFigures(id, storeNames.get(id), 0, 0)).toList()));
                continue;
            }
            LocalDate last = start.plusMonths(3).minusDays(1);
            LocalDate end = last.isAfter(asOf) ? asOf : last;
            long quarterRevenue = 0;
            Map<Long, Long> storeRevenue = new LinkedHashMap<>();
            for (TaxDay d : inYear) {
                if (!d.day().isBefore(start) && !d.day().isAfter(end)) {
                    quarterRevenue += d.netRevenue();
                    vatSoFar += d.netVat();
                    storeRevenue.merge(d.storeId(), d.netRevenue(), Long::sum);
                    storeVatSoFar.merge(d.storeId(), d.netVat(), Long::sum);
                }
            }
            long revenueAtEnd = valueAt(cumulative, end, 0L);
            boolean taxed = revenueAtEnd > limit;
            long vatDue = taxed ? vatSoFar : 0;
            long prepayDue = round(valueAt(prepaid, end, BigDecimal.ZERO));
            List<StoreFigures> stores = new ArrayList<>();
            for (long id : storeIds) {
                long due = taxed ? storeVatSoFar.getOrDefault(id, 0L) : 0;
                stores.add(new StoreFigures(id, storeNames.get(id), storeRevenue.getOrDefault(id, 0L),
                        due - storeVatDueBefore.getOrDefault(id, 0L)));
                storeVatDueBefore.put(id, due);
            }
            quarters.add(new Quarter(quarter, true, quarterRevenue, revenueAtEnd, vatDue - vatDueBefore,
                    prepayDue - prepayDueBefore, stores));
            vatDueBefore = vatDue;
            prepayDueBefore = prepayDue;
        }

        long cost = inYear.stream().mapToLong(d -> d.cost() + d.correctionCost()).sum();
        long kept = inYear.stream().mapToLong(TaxDay::depositsForfeited).sum();
        long income = revenue - cost + kept;
        BigDecimal pitRate = revenue > limit ? band(rules.pitBands(), revenue) : null;
        long pitEstimate = pitRate == null ? 0
                : round(BigDecimal.valueOf(Math.max(0, income)).multiply(pitRate).movePointLeft(2));
        Total total = new Total(revenue, vatDueBefore, prepayDueBefore, cost, kept, income, pitRate, pitEstimate,
                pitEstimate - prepayDueBefore);

        List<Threshold> thresholds = watched.entrySet().stream().map(entry -> new Threshold(entry.getKey(),
                List.copyOf(entry.getValue()), crossedOn.get(entry.getKey()))).toList();
        long withoutVat = inYear.stream().mapToLong(TaxDay::withoutVat).sum();
        return new Estimate(quarters, total, thresholds, withoutVat);
    }

    /**
     * The year's amounts to watch, lowest first; one amount may mean several things (50 billion in 2026). The first PIT
     * band starts at the exempt limit (MSG385), so only the bands after it change the rate.
     */
    private static Map<Long, Set<ThresholdKind>> thresholds(HouseholdTaxRules rules) {
        Map<Long, Set<ThresholdKind>> watched = new TreeMap<>();
        watched.computeIfAbsent(rules.exemptLimit(), k -> EnumSet.noneOf(ThresholdKind.class))
                .add(ThresholdKind.VAT_EXEMPT);
        rules.pitBands().stream().skip(1).map(PitBand::revenueAbove).forEach(above ->
                watched.computeIfAbsent(above, k -> EnumSet.noneOf(ThresholdKind.class)).add(ThresholdKind.PIT_BAND));
        watched.computeIfAbsent(rules.monthlyFilingLimit(), k -> EnumSet.noneOf(ThresholdKind.class))
                .add(ThresholdKind.MONTHLY_FILING);
        return watched;
    }

    /**
     * The rate of the highest band {@code revenue} is above (a band's own amount still pays the band below), or null
     * when it is above none.
     */
    private static BigDecimal band(List<PitBand> bands, long revenue) {
        return bands.stream().filter(b -> revenue > b.revenueAbove()).reduce((lower, higher) -> higher)
                .map(PitBand::rate).orElse(null);
    }

    /** The value at the end of {@code day}: that of the last day with figures up to it. */
    private static <T> T valueAt(TreeMap<LocalDate, T> byDay, LocalDate day, T none) {
        Map.Entry<LocalDate, T> found = byDay.floorEntry(day);
        return found == null ? none : found.getValue();
    }

    private static long round(BigDecimal amount) {
        return amount.setScale(0, RoundingMode.HALF_UP).longValueExact();
    }
}
