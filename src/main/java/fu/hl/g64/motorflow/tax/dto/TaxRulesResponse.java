package fu.hl.g64.motorflow.tax.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * The household tax rules: {@code current} is the set in force today and {@code scheduled} the one waiting for its
 * day (null if none); {@code history} holds every set, newest first, the waiting one included.
 */
public record TaxRulesResponse(RuleSet current, RuleSet scheduled, List<RuleSet> history) {

    /**
     * One set. It applies from {@code effectiveFrom} up to the day before {@code effectiveTo}, the next set's day
     * (null while open). {@code setById} and {@code setByName} are null for the set the system wrote from the law.
     */
    public record RuleSet(long id, LocalDate effectiveFrom, LocalDate effectiveTo, State state, BigDecimal vatRate,
                          BigDecimal pitPrepayRate, long exemptLimit, long monthlyFilingLimit, List<PitBand> pitBands,
                          String note, Long setById, String setByName, LocalDateTime setAt) {
    }

    /** Yearly revenue above {@code revenueAbove} pays {@code rate}% of income, up to the next band. */
    public record PitBand(long revenueAbove, BigDecimal rate) {
    }

    /** Where a set is, from the days alone: waiting for its day, in force, or followed by a later set. */
    public enum State {
        SCHEDULED, ACTIVE, SUPERSEDED
    }
}
