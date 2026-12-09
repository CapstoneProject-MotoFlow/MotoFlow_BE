package fu.hl.g64.motorflow.tax.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * One PIT band of a {@link TaxRuleSet}: when the household's yearly revenue is above {@code revenueAbove}, and below
 * the next band's, its yearly PIT is {@code rate}% of its income. The first band starts at the set's exempt limit.
 */
@Entity
@Table(name = "tax_pit_band")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TaxPitBand {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_set_id", nullable = false)
    private long ruleSetId;

    @Column(name = "revenue_above", nullable = false)
    private long revenueAbove;

    @Column(nullable = false, precision = 5, scale = 2)
    private BigDecimal rate;

    public static TaxPitBand of(long ruleSetId, long revenueAbove, BigDecimal rate) {
        TaxPitBand band = new TaxPitBand();
        band.ruleSetId = ruleSetId;
        band.revenueAbove = revenueAbove;
        band.rate = rate.setScale(2, RoundingMode.HALF_UP);
        return band;
    }
}
