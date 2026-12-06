package fu.hl.g64.motorflow.pricing.helper;

import fu.hl.g64.motorflow.pricing.entity.enums.PolicyType;
import fu.hl.g64.motorflow.pricing.helper.PricingRuleVersions.Version;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * The chain-wide pricing rules, cached (R4 III.2.1, "Pricing rules"): markup rates, discount threshold, minimum
 * margin, expiry warning days and the two household tax rates (HKD item 3). The cache holds every ACTIVE version of a
 * rule, current and scheduled, and the version in force is picked by time on each call, so a scheduled version starts
 * at its time without an edit.
 * The versions come from {@link PricingRuleVersions}, a separate bean so that its cache is used (a call to a
 * {@code @Cacheable} method of the same class would skip the cache). Saving a rule clears the cache after the commit.
 * The retail price of each part is not a rule and is not cached.
 */
@Component
@RequiredArgsConstructor
public class PricingRules {

    /**
     * HKD item 3: the rates in use while Owner has set none (a new database after deploy, the test database, CI). Not
     * in the configuration: once Owner sets a rate the default is never used again. A migration cannot seed a rate
     * instead, because pricing_policy.set_by must name a user and a new database has none yet. When the law changes a
     * rate, Owner sets the new one on Pricing Rules.
     */
    public static final BigDecimal DEFAULT_VAT_RATE = BigDecimal.ONE;
    public static final BigDecimal DEFAULT_PIT_PREPAY_RATE = new BigDecimal("0.5");

    private final PricingRuleVersions cached;

    /** The rate of a chain-wide limit or household tax rate in force at {@code now}, or null if Owner set none. */
    public BigDecimal rateInEffect(PolicyType type, LocalDateTime now) {
        return inEffect(type, now).map(Version::rate).orElse(null);
    }

    /** HKD item 3: the VAT rate on revenue in force at {@code at}, in percent; the default while Owner set none. */
    public BigDecimal householdVatRate(LocalDateTime at) {
        BigDecimal rate = rateInEffect(PolicyType.HKD_VAT_RATE, at);
        return rate == null ? DEFAULT_VAT_RATE : rate;
    }

    /** HKD item 3: the provisional PIT rate on revenue in force at {@code at}, in percent; the default while unset. */
    public BigDecimal pitPrepayRate(LocalDateTime at) {
        BigDecimal rate = rateInEffect(PolicyType.HKD_PIT_PREPAY_RATE, at);
        return rate == null ? DEFAULT_PIT_PREPAY_RATE : rate;
    }

    /** The expiry warning days in force at {@code now}, or null if the Owner has not set them (BR-76). */
    public Integer expiryWarningDaysInEffect(LocalDateTime now) {
        return inEffect(PolicyType.EXPIRY_WARNING, now).map(Version::expiryWarningDays).orElse(null);
    }

    /** The markup rows in force at {@code now}: those of the latest effective date that has started. */
    public List<Version> markupRulesInEffect(LocalDateTime now) {
        List<Version> started = cached.versions(PolicyType.MARKUP_RATE).stream()
                .filter(v -> v.startedBy(now))
                .toList();
        if (started.isEmpty()) {
            return List.of();
        }
        LocalDateTime latest = started.getFirst().effectiveFrom();
        return started.stream().filter(v -> v.effectiveFrom().equals(latest)).toList();
    }

    private Optional<Version> inEffect(PolicyType type, LocalDateTime now) {
        // Newest first: the first version that has started is the one in force.
        return cached.versions(type).stream()
                .filter(v -> v.categoryId() == null && v.productId() == null && v.startedBy(now))
                .findFirst();
    }
}
