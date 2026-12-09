package fu.hl.g64.motorflow.tax.service;

import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.tax.dto.TaxRulesRequest;
import fu.hl.g64.motorflow.tax.dto.TaxRulesResponse;

/**
 * Household tax rules (HKD item 3): Admin sets them as one whole set per day, Owner views them. A set applies from its
 * day (today or later). A set waits for its day at most one at a time: a new set for a later day replaces the one
 * waiting, while a new set for today leaves it in place and replaces only a set saved earlier for today.
 */
public interface TaxRuleService {

    /** The set in force, the one waiting for its day and every set. */
    TaxRulesResponse taxRules();

    /**
     * Saves a new set from the chosen day. MSG385 bands that do not go up or do not start at the exempt limit, MSG125
     * a day before today.
     */
    TaxRulesResponse setTaxRules(AuthenticatedUser admin, TaxRulesRequest request);
}
