package fu.hl.g64.motorflow.pricing.dto;

import fu.hl.g64.motorflow.pricing.entity.enums.PolicyType;
import fu.hl.g64.motorflow.pricing.helper.PricingRules;

import java.math.BigDecimal;

/**
 * UC-38: the chain-wide rates Owner sets with an effective date, each saved on its own: the two limits for selling and
 * the two household tax rates (HKD item 3).
 */
public enum SalesLimitType {
    /** Maximum invoice-wide discount rate (BR-11); none set means no limit. */
    DISCOUNT_THRESHOLD(PolicyType.DISCOUNT_THRESHOLD, null),
    /** Minimum margin over the moving average cost (BR-88); none set counts as 0. */
    MINIMUM_MARGIN(PolicyType.MINIMUM_MARGIN, BigDecimal.ZERO),
    /** VAT rate on revenue, fixed on each order when it completes. */
    HKD_VAT_RATE(PolicyType.HKD_VAT_RATE, PricingRules.DEFAULT_VAT_RATE),
    /** Rate of the provisional PIT on revenue. */
    HKD_PIT_PREPAY_RATE(PolicyType.HKD_PIT_PREPAY_RATE, PricingRules.DEFAULT_PIT_PREPAY_RATE);

    private final PolicyType policyType;
    private final BigDecimal defaultRate;

    SalesLimitType(PolicyType policyType, BigDecimal defaultRate) {
        this.policyType = policyType;
        this.defaultRate = defaultRate;
    }

    public PolicyType policyType() {
        return policyType;
    }

    /** The rate the system uses while Owner has set none, or null when there is then no limit. */
    public BigDecimal defaultRate() {
        return defaultRate;
    }
}
