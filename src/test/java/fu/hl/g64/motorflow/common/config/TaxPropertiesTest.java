package fu.hl.g64.motorflow.common.config;

import fu.hl.g64.motorflow.common.config.TaxProperties.PitBand;
import fu.hl.g64.motorflow.common.config.TaxProperties.YearRules;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** HKD item 3: the yearly tax rules in application.properties, and the checks that stop the app on a wrong block. */
class TaxPropertiesTest {

    private static final long BILLION = 1_000_000_000L;

    @Test
    void theCommittedRulesBindAndLaterYearsUseThem() throws IOException {
        Properties file = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/application.properties")) {
            file.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        TaxProperties tax = new Binder(new MapConfigurationPropertySource(file))
                .bind("motoflow.tax", TaxProperties.class).get();

        YearRules rules = tax.rulesFor(2026).orElseThrow();
        assertThat(rules.exemptLimit()).isEqualTo(BILLION);
        assertThat(rules.monthlyFilingLimit()).isEqualTo(50 * BILLION);
        assertThat(rules.pitBands()).containsExactly(band(3 * BILLION, "15"), band(50 * BILLION, "17"),
                band(null, "20"));
        assertThat(tax.rulesFor(2030)).containsSame(rules);
        assertThat(tax.rulesFor(2025)).isEmpty();
    }

    @Test
    void aYearWithoutABlockTakesTheLatestBlockBeforeItWhole() {
        YearRules from2026 = rules(BILLION, band(3 * BILLION, "15"), band(null, "17"));
        YearRules from2028 = rules(2 * BILLION, band(null, "10"));
        TaxProperties tax = new TaxProperties(Map.of(2028, from2028, 2026, from2026));

        assertThat(tax.rulesFor(2026)).containsSame(from2026);
        assertThat(tax.rulesFor(2027)).containsSame(from2026);
        assertThat(tax.rulesFor(2028)).containsSame(from2028);
        assertThat(tax.rulesFor(2031)).containsSame(from2028);
    }

    @Test
    void aWrongBlockStopsTheApp() {
        assertRefused(Map.of(), "at least one year");
        assertRefused(Map.of(2026, rules(0, band(null, "15"))), "exempt-limit");
        assertRefused(Map.of(2026, new YearRules(BILLION, 50 * BILLION, List.of())), "pit-bands is empty");
        assertRefused(Map.of(2026, rules(BILLION, band(3 * BILLION, "15"), band(3 * BILLION, "17"), band(null, "20"))),
                "pit-bands[1].up-to");
        assertRefused(Map.of(2026, rules(BILLION, band(null, "15"), band(null, "20"))), "pit-bands[0]");
        assertRefused(Map.of(2026, rules(BILLION, band(3 * BILLION, "15"))), "pit-bands[0]");
        assertRefused(Map.of(2026, rules(BILLION, band(null, "0"))), "pit-bands[0].rate");
        assertRefused(Map.of(2026, rules(BILLION, band(null, "100.5"))), "pit-bands[0].rate");
    }

    private static void assertRefused(Map<Integer, YearRules> years, String message) {
        assertThatThrownBy(() -> new TaxProperties(years)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(message);
    }

    private static YearRules rules(long exemptLimit, PitBand... bands) {
        return new YearRules(exemptLimit, 50 * BILLION, Arrays.asList(bands));
    }

    private static PitBand band(Long upTo, String rate) {
        return new PitBand(upTo, new BigDecimal(rate));
    }
}
