package fu.hl.g64.motorflow.pricing.entity.enums;

/** Values of pricing_policy.policy_type (CHECK in the schema). */
public enum PolicyType {
    RETAIL_PRICE,
    MARKUP_RATE,
    DISCOUNT_THRESHOLD,
    MINIMUM_MARGIN,
    EXPIRY_WARNING,
    /** HKD item 3: VAT rate on the revenue of the household business, in percent. */
    HKD_VAT_RATE,
    /** HKD item 3: rate of the provisional PIT paid on revenue each quarter, in percent. */
    HKD_PIT_PREPAY_RATE
}
