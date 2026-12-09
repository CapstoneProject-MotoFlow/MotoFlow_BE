package fu.hl.g64.motorflow.pricing.dto;

import fu.hl.g64.motorflow.pricing.entity.enums.PolicyType;

import java.math.BigDecimal;

/** UC-38: the two chain-wide limits for selling that Owner sets with an effective date, each saved on its own. */
public enum SalesLimitType {
    /** Maximum invoice-wide discount rate (BR-11); none set means no limit. */
    DISCOUNT_THRESHOLD(PolicyType.DISCOUNT_THRESHOLD, null),
    /** Minimum margin over the moving average cost (BR-88); none set counts as 0. */
    MINIMUM_MARGIN(PolicyType.MINIMUM_MARGIN, BigDecimal.ZERO);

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
