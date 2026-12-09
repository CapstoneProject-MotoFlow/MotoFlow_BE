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
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * One set of household tax rules (HKD item 3), in force from {@code effectiveFrom} until the next set's day: the VAT
 * rate fixed on each order at completion, the provisional PIT rate, the yearly limits and, in {@link TaxPitBand}, the
 * PIT bands. Admin sets a whole set at once; a set is never updated, only replaced by deleting it (with its bands)
 * before its day or on the day it was saved. Rates are in percent, amounts in VND.
 */
@Entity
@Table(name = "tax_rule_set")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TaxRuleSet {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "effective_from", nullable = false)
    private LocalDate effectiveFrom;

    @Column(name = "vat_rate", nullable = false, precision = 5, scale = 2)
    private BigDecimal vatRate;

    @Column(name = "pit_prepay_rate", nullable = false, precision = 5, scale = 2)
    private BigDecimal pitPrepayRate;

    /** Yearly revenue up to which (inclusive) the household pays no VAT and no PIT. */
    @Column(name = "exempt_limit", nullable = false)
    private long exemptLimit;

    /** Yearly revenue above which the household files VAT monthly instead of quarterly. */
    @Column(name = "monthly_filing_limit", nullable = false)
    private long monthlyFilingLimit;

    @Column(length = 255)
    private String note;

    /** Null for the sets migration V35 wrote. */
    @Column(name = "set_by")
    private Long setBy;

    @Column(name = "set_at", nullable = false)
    private LocalDateTime setAt;

    public static TaxRuleSet of(LocalDate effectiveFrom, BigDecimal vatRate, BigDecimal pitPrepayRate, long exemptLimit,
                                long monthlyFilingLimit, String note, long setBy, LocalDateTime now) {
        TaxRuleSet set = new TaxRuleSet();
        set.effectiveFrom = effectiveFrom;
        set.vatRate = vatRate.setScale(2, RoundingMode.HALF_UP);
        set.pitPrepayRate = pitPrepayRate.setScale(2, RoundingMode.HALF_UP);
        set.exemptLimit = exemptLimit;
        set.monthlyFilingLimit = monthlyFilingLimit;
        set.note = note == null || note.isBlank() ? null : note.strip();
        set.setBy = setBy;
        set.setAt = now;
        return set;
    }
}
