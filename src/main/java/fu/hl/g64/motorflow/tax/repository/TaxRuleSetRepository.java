package fu.hl.g64.motorflow.tax.repository;

import fu.hl.g64.motorflow.tax.entity.TaxRuleSet;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface TaxRuleSetRepository extends JpaRepository<TaxRuleSet, Long> {

    /**
     * Holds the writers of the tax rules one after another until the transaction ends, so two saves cannot both
     * replace the same set.
     */
    @Query(value = "select 1 from pg_advisory_xact_lock(hashtext('TAX_RULES'))", nativeQuery = true)
    Integer lockRules();

    /** Every set, newest first. */
    List<TaxRuleSet> findAllByOrderByEffectiveFromDesc();

    Optional<TaxRuleSet> findByEffectiveFrom(LocalDate day);

    /** The sets waiting for a day after {@code day}. */
    List<TaxRuleSet> findByEffectiveFromAfter(LocalDate day);
}
