package fu.hl.g64.motorflow.tax.repository;

import fu.hl.g64.motorflow.tax.entity.TaxPitBand;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface TaxPitBandRepository extends JpaRepository<TaxPitBand, Long> {

    /** The bands of the given sets, lowest first within a set. */
    List<TaxPitBand> findByRuleSetIdInOrderByRuleSetIdAscRevenueAboveAsc(Collection<Long> ruleSetIds);

    /** Every band, lowest first within a set. */
    List<TaxPitBand> findAllByOrderByRuleSetIdAscRevenueAboveAsc();
}
