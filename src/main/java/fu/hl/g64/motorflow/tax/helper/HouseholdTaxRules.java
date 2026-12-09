package fu.hl.g64.motorflow.tax.helper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * A read-only copy of one set of household tax rules and its PIT bands (lowest first), as {@link TaxRules} gives it
 * out; never the JPA entities. Rates are in percent, amounts in VND.
 */
public record HouseholdTaxRules(LocalDate effectiveFrom, BigDecimal vatRate, BigDecimal pitPrepayRate,
                                long exemptLimit, long monthlyFilingLimit, List<PitBand> pitBands) {

    public HouseholdTaxRules {
        pitBands = List.copyOf(pitBands);
    }

    /** Yearly revenue above {@code revenueAbove} pays {@code rate}% of income, up to the next band. */
    public record PitBand(long revenueAbove, BigDecimal rate) {
    }
}
