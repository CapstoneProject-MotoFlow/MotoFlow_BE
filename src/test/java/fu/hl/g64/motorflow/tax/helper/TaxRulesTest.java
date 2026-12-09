package fu.hl.g64.motorflow.tax.helper;

import fu.hl.g64.motorflow.tax.helper.HouseholdTaxRules.PitBand;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The set in force is the one of the latest day that has started, for the whole of that day. */
class TaxRulesTest {

    private final TaxRuleVersions versions = mock(TaxRuleVersions.class);
    private final TaxRules rules = new TaxRules(versions);

    @Test
    void picksTheSetOfTheLatestDayThatHasStarted() {
        HouseholdTaxRules law = set(LocalDate.of(2026, 1, 1), "1", "0.5");
        HouseholdTaxRules cut = set(LocalDate.of(2026, 10, 20), "0.5", "0.25");
        when(versions.all()).thenReturn(List.of(cut, law));

        assertThat(rules.rulesInForce(LocalDate.of(2025, 12, 31))).isEmpty();
        assertThat(rules.rulesInForce(LocalDate.of(2026, 1, 1))).contains(law);
        assertThat(rules.rulesInForce(LocalDate.of(2026, 10, 19))).contains(law);
        assertThat(rules.rulesInForce(LocalDate.of(2026, 10, 20))).contains(cut);
        // A set covers its whole day, from midnight.
        assertThat(rules.vatRate(LocalDateTime.of(2026, 10, 20, 0, 0))).isEqualByComparingTo("0.5");
        assertThat(rules.vatRate(LocalDateTime.of(2026, 10, 19, 23, 59))).isEqualByComparingTo("1");
        assertThat(rules.pitPrepayRate(LocalDate.of(2026, 12, 31))).isEqualByComparingTo("0.25");
    }

    @Test
    void aDayBeforeEverySetHasNoRates() {
        when(versions.all()).thenReturn(List.of(set(LocalDate.of(2026, 1, 1), "1", "0.5")));

        assertThatThrownBy(() -> rules.vatRate(LocalDateTime.of(2025, 6, 1, 10, 0)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("2025-06-01");
    }

    private static HouseholdTaxRules set(LocalDate from, String vatRate, String pitPrepayRate) {
        return new HouseholdTaxRules(from, new BigDecimal(vatRate), new BigDecimal(pitPrepayRate), 1_000_000_000L,
                50_000_000_000L, List.of(new PitBand(1_000_000_000L, new BigDecimal("15"))));
    }
}
