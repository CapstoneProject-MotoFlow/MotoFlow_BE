package fu.hl.g64.motorflow.tax.helper;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * The household tax rules in force (HKD item 3), cached: the set of the latest day that has started. A set applies
 * for the whole of its day, so a set saved "from today" also covers the earlier hours; orders completed before the
 * save keep the VAT rate they were given. The cache holds every set, so a set waiting for its day starts without a
 * save. Migration V35 writes a set from 01/01/2026, so a day from then on always has one.
 */
@Component
@RequiredArgsConstructor
public class TaxRules {

    private final TaxRuleVersions cached;

    /** The set in force on {@code day}, or empty before the first set. */
    public Optional<HouseholdTaxRules> rulesInForce(LocalDate day) {
        // Newest first: the first set that has started is the one in force.
        return cached.all().stream().filter(set -> !set.effectiveFrom().isAfter(day)).findFirst();
    }

    /** HKD item 2a: the VAT rate on revenue in force at {@code at}, in percent, fixed on an order at completion. */
    public BigDecimal vatRate(LocalDateTime at) {
        return inForce(at.toLocalDate()).vatRate();
    }

    /** HKD item 3: the provisional PIT rate on revenue in force on {@code day}, in percent. */
    public BigDecimal pitPrepayRate(LocalDate day) {
        return inForce(day).pitPrepayRate();
    }

    private HouseholdTaxRules inForce(LocalDate day) {
        return rulesInForce(day).orElseThrow(() -> new IllegalStateException(
                "No household tax rules in force on " + day + "; migration V35 writes a set from 2026-01-01"));
    }
}
