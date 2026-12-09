package fu.hl.g64.motorflow.report.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * HKD item 7 (Owner): the household's estimated tax for one year, from 01/01 to {@code asOf} (today, or 31/12 of a
 * past year). Amounts in VND, rates in percent. An estimate for the Owner, not a tax return: the accountant files.
 * <p>
 * Revenue is the net revenue of UC-87 (completed orders plus their corrections). VAT is the VAT fixed on each order at
 * completion, counted only once the household's revenue of the year passes {@code rules.exemptLimit}; the quarter that
 * passes it takes the VAT of the quarters before. The provisional PIT is worked out day by day on the revenue above the
 * limit at the rate in force that day. {@code ordersWithoutVat} counts the completed orders and corrections that carry
 * no VAT, so VAT is short by theirs.
 */
public record EstimatedTaxReport(int year, LocalDate asOf, Rules rules, List<Quarter> quarters, Total total,
                                 List<Threshold> thresholds, long ordersWithoutVat) {

    /**
     * The rules used: the set Admin saved that is in force on {@code asOf}, from {@code effectiveFrom}. Its limits and
     * PIT bands count for the whole year; the provisional PIT of each day takes the rate in force that day.
     */
    public record Rules(LocalDate effectiveFrom, long exemptLimit, long monthlyFilingLimit, List<PitBand> pitBands,
                        BigDecimal vatRateNow, BigDecimal pitPrepayRateNow) {
    }

    /** Yearly revenue above {@code revenueAbove} is taxed at {@code rate}, up to the next band; lowest band first. */
    public record PitBand(long revenueAbove, BigDecimal rate) {
    }

    /**
     * One quarter, up to {@code asOf} for the current one. {@code cumulativeRevenue} is the year's revenue at its end.
     * A quarter that has not started shows 0.
     */
    public record Quarter(int quarter, boolean started, long revenue, long cumulativeRevenue, long vat, long pitPrepay,
                          List<StoreFigures> stores) {
    }

    /** One store's revenue and VAT in the quarter; the VAT of the stores adds up to the household's. */
    public record StoreFigures(long storeId, String storeName, long revenue, long vat) {
    }

    /**
     * The year so far. {@code estimatedIncome} = revenue − cost of goods sold (with corrections) + deposits kept; goods
     * written off are not taken off. {@code pitRate} is the band of the year's revenue, null while it is within the
     * exempt limit; {@code pitEstimate} = income × rate (0 when income is negative); {@code toSettle} = pitEstimate −
     * pitPrepay, negative when more was paid ahead.
     */
    public record Total(long revenue, long vat, long pitPrepay, long cost, long depositsForfeited, long estimatedIncome,
                        BigDecimal pitRate, long pitEstimate, long toSettle) {
    }

    /**
     * A revenue amount to watch and what it changes; {@code crossedOn} is the first day the year's revenue passed it,
     * null while it has not.
     */
    public record Threshold(long amount, List<ThresholdKind> kinds, LocalDate crossedOn) {
    }

    /** VAT and PIT start (VAT_EXEMPT), the PIT rate changes (PIT_BAND), VAT is filed monthly (MONTHLY_FILING). */
    public enum ThresholdKind {
        VAT_EXEMPT, PIT_BAND, MONTHLY_FILING
    }
}
