package fu.hl.g64.motorflow.tax.helper;

import fu.hl.g64.motorflow.common.config.CacheConfig;
import fu.hl.g64.motorflow.tax.entity.TaxPitBand;
import fu.hl.g64.motorflow.tax.helper.HouseholdTaxRules.PitBand;
import fu.hl.g64.motorflow.tax.repository.TaxPitBandRepository;
import fu.hl.g64.motorflow.tax.repository.TaxRuleSetRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The cached sets of household tax rules, read by {@link TaxRules}: a separate bean so that its cache is used (a call
 * to a {@code @Cacheable} method of the same class would skip the cache). Saving a set clears the cache after the
 * commit.
 */
@Component
@RequiredArgsConstructor
public class TaxRuleVersions {

    private final TaxRuleSetRepository sets;
    private final TaxPitBandRepository bands;

    /** Every set with its bands, newest first, including one still waiting for its day. */
    @Cacheable(cacheNames = CacheConfig.TAX_RULES)
    @Transactional(readOnly = true)
    public List<HouseholdTaxRules> all() {
        Map<Long, List<PitBand>> bandsBySet = bands.findAllByOrderByRuleSetIdAscRevenueAboveAsc().stream()
                .collect(Collectors.groupingBy(TaxPitBand::getRuleSetId,
                        Collectors.mapping(b -> new PitBand(b.getRevenueAbove(), b.getRate()), Collectors.toList())));
        return sets.findAllByOrderByEffectiveFromDesc().stream()
                .map(s -> new HouseholdTaxRules(s.getEffectiveFrom(), s.getVatRate(), s.getPitPrepayRate(),
                        s.getExemptLimit(), s.getMonthlyFilingLimit(), bandsBySet.getOrDefault(s.getId(), List.of())))
                .toList();
    }
}
