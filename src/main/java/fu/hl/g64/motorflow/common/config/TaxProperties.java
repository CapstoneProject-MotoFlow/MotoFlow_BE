package fu.hl.g64.motorflow.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Settings under motoflow.tax.* (see application.properties): the household tax rules set by law for each year
 * (HKD item 3, Luật TNCN Điều 7.2). The VAT rate and the provisional PIT rate are not here: Owner sets those with an
 * effective date (PricingRules). A wrong block stops the app at startup.
 */
@ConfigurationProperties("motoflow.tax")
public record TaxProperties(Map<Integer, YearRules> years) {

    /**
     * @param exemptLimit        yearly revenue up to which the household pays no VAT and no PIT
     * @param monthlyFilingLimit yearly revenue above which the household files VAT monthly instead of quarterly
     * @param pitBands           annual PIT rate on income by yearly revenue, lowest band first
     */
    public record YearRules(long exemptLimit, long monthlyFilingLimit, List<PitBand> pitBands) {
    }

    /** One PIT band: revenue up to {@code upTo} (inclusive) is taxed at {@code rate}%; the last band has no limit. */
    public record PitBand(Long upTo, BigDecimal rate) {
    }

    public TaxProperties {
        if (years == null || years.isEmpty()) {
            throw new IllegalStateException("motoflow.tax.years needs at least one year");
        }
        years.forEach(TaxProperties::check);
        years = Collections.unmodifiableSortedMap(new TreeMap<>(years));
    }

    /**
     * The rules of the latest year declared at or before {@code year}, taken whole (keys are never mixed between years),
     * or empty when {@code year} is before the first year declared.
     */
    public Optional<YearRules> rulesFor(int year) {
        return years.entrySet().stream().filter(entry -> entry.getKey() <= year)
                .reduce((earlier, later) -> later).map(Map.Entry::getValue);
    }

    private static void check(Integer year, YearRules rules) {
        String at = "motoflow.tax.years." + year;
        if (rules == null) {
            throw new IllegalStateException(at + " is empty");
        }
        if (rules.exemptLimit() <= 0 || rules.monthlyFilingLimit() <= 0) {
            throw new IllegalStateException(at + ": exempt-limit and monthly-filing-limit must be above 0");
        }
        List<PitBand> bands = rules.pitBands();
        if (bands == null || bands.isEmpty()) {
            throw new IllegalStateException(at + ".pit-bands is empty");
        }
        long previous = 0;
        for (int i = 0; i < bands.size(); i++) {
            PitBand band = bands.get(i);
            String bandAt = at + ".pit-bands[" + i + "]";
            if (band == null || band.rate() == null || band.rate().signum() <= 0
                    || band.rate().compareTo(BigDecimal.valueOf(100)) > 0) {
                throw new IllegalStateException(bandAt + ".rate must be above 0 and at most 100");
            }
            boolean last = i == bands.size() - 1;
            if (last != (band.upTo() == null)) {
                throw new IllegalStateException(bandAt + ": only the last band has no up-to");
            }
            if (!last) {
                if (band.upTo() <= previous) {
                    throw new IllegalStateException(bandAt + ".up-to must be above the band before it");
                }
                previous = band.upTo();
            }
        }
    }
}
