package fu.hl.g64.motorflow.tax.service.impl;

import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.common.config.CacheConfig;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.tax.dto.TaxRulesRequest;
import fu.hl.g64.motorflow.tax.dto.TaxRulesResponse;
import fu.hl.g64.motorflow.tax.dto.TaxRulesResponse.PitBand;
import fu.hl.g64.motorflow.tax.dto.TaxRulesResponse.RuleSet;
import fu.hl.g64.motorflow.tax.dto.TaxRulesResponse.State;
import fu.hl.g64.motorflow.tax.entity.TaxPitBand;
import fu.hl.g64.motorflow.tax.entity.TaxRuleSet;
import fu.hl.g64.motorflow.tax.repository.TaxPitBandRepository;
import fu.hl.g64.motorflow.tax.repository.TaxRuleSetRepository;
import fu.hl.g64.motorflow.tax.service.TaxRuleService;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class TaxRuleServiceImpl implements TaxRuleService {

    static final String AUDIT_ENTITY = "TAX_RULE_SET";
    private static final String RULES_SET = "TAX_RULES_SET";

    private final TaxRuleSetRepository sets;
    private final TaxPitBandRepository bands;
    private final AuditLogRepository auditLog;
    private final UserAccountRepository users;
    private final Clock clock;

    @Transactional(readOnly = true)
    @Override
    public TaxRulesResponse taxRules() {
        LocalDate today = LocalDate.now(clock);
        List<TaxRuleSet> newestFirst = sets.findAllByOrderByEffectiveFromDesc();
        Map<Long, List<TaxPitBand>> bandsBySet = bandsOf(newestFirst);
        Map<Long, String> names = users.findAllById(newestFirst.stream().map(TaxRuleSet::getSetBy)
                        .filter(Objects::nonNull).distinct().toList()).stream()
                .collect(Collectors.toMap(UserAccount::getId, UserAccount::getFullName));

        List<RuleSet> history = new ArrayList<>();
        boolean currentSeen = false;
        for (int i = 0; i < newestFirst.size(); i++) {
            TaxRuleSet set = newestFirst.get(i);
            State state;
            if (set.getEffectiveFrom().isAfter(today)) {
                state = State.SCHEDULED;
            } else if (!currentSeen) {
                state = State.ACTIVE;
                currentSeen = true;
            } else {
                state = State.SUPERSEDED;
            }
            LocalDate endsOn = i == 0 ? null : newestFirst.get(i - 1).getEffectiveFrom();
            history.add(new RuleSet(set.getId(), set.getEffectiveFrom(), endsOn, state, set.getVatRate(),
                    set.getPitPrepayRate(), set.getExemptLimit(), set.getMonthlyFilingLimit(),
                    bandsBySet.getOrDefault(set.getId(), List.of()).stream()
                            .map(b -> new PitBand(b.getRevenueAbove(), b.getRate())).toList(),
                    set.getNote(), set.getSetBy(), set.getSetBy() == null ? null : names.get(set.getSetBy()),
                    set.getSetAt()));
        }
        RuleSet current = history.stream().filter(s -> s.state() == State.ACTIVE).findFirst().orElse(null);
        // Newest first, so the last set still waiting is the next one to apply.
        RuleSet scheduled = history.stream().filter(s -> s.state() == State.SCHEDULED)
                .reduce((newer, older) -> older).orElse(null);
        return new TaxRulesResponse(current, scheduled, history);
    }

    @CacheEvict(cacheNames = CacheConfig.TAX_RULES, allEntries = true)
    @Transactional
    @Override
    public TaxRulesResponse setTaxRules(AuthenticatedUser admin, TaxRulesRequest request) {
        requireBandsGoingUpFromTheLimit(request);
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        LocalDate from = request.effectiveDate();
        if (from.isBefore(today)) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG125");
        }
        sets.lockRules();

        // A later day replaces the set waiting; today replaces only a set saved earlier for today, as orders completed
        // since then keep the VAT rate they were given.
        List<TaxRuleSet> replaced = from.isAfter(today) ? sets.findByEffectiveFromAfter(today)
                : sets.findByEffectiveFrom(from).map(List::of).orElse(List.of());
        Map<String, Object> oldData = null;
        if (!replaced.isEmpty()) {
            Map<Long, List<TaxPitBand>> replacedBands = bandsOf(replaced);
            oldData = Map.of("replaced", replaced.stream()
                    .map(set -> values(set, replacedBands.getOrDefault(set.getId(), List.of()))).toList());
            // Deleted at once, before the insert, because the new set may take the same day; the bands go with them.
            sets.deleteAllInBatch(replaced);
        }

        TaxRuleSet saved = sets.save(TaxRuleSet.of(from, request.vatRate(), request.pitPrepayRate(),
                request.exemptLimit(), request.monthlyFilingLimit(), request.note(), admin.id(), now));
        List<TaxPitBand> savedBands = bands.saveAll(request.pitBands().stream()
                .map(band -> TaxPitBand.of(saved.getId(), band.revenueAbove(), band.rate())).toList());
        auditLog.save(AuditLog.record(AUDIT_ENTITY, saved.getId(), RULES_SET, admin.id(), null, oldData,
                values(saved, savedBands), now));
        return taxRules();
    }

    /** MSG385: the first band starts at the exempt limit and each band starts above the one before. */
    private static void requireBandsGoingUpFromTheLimit(TaxRulesRequest request) {
        List<TaxRulesRequest.PitBand> pitBands = request.pitBands();
        boolean valid = pitBands.getFirst().revenueAbove() == request.exemptLimit().longValue();
        for (int i = 1; i < pitBands.size(); i++) {
            valid &= pitBands.get(i).revenueAbove() > pitBands.get(i - 1).revenueAbove();
        }
        if (!valid) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG385");
        }
    }

    private Map<Long, List<TaxPitBand>> bandsOf(List<TaxRuleSet> of) {
        if (of.isEmpty()) {
            return Map.of();
        }
        return bands.findByRuleSetIdInOrderByRuleSetIdAscRevenueAboveAsc(of.stream().map(TaxRuleSet::getId).toList())
                .stream().collect(Collectors.groupingBy(TaxPitBand::getRuleSetId));
    }

    /** One set as kept in audit_log. */
    private static Map<String, Object> values(TaxRuleSet set, List<TaxPitBand> setBands) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("effective_from", set.getEffectiveFrom().toString());
        values.put("vat_rate", set.getVatRate());
        values.put("pit_prepay_rate", set.getPitPrepayRate());
        values.put("exempt_limit", set.getExemptLimit());
        values.put("monthly_filing_limit", set.getMonthlyFilingLimit());
        values.put("pit_bands", setBands.stream().map(b -> Map.<String, Object>of("revenue_above", b.getRevenueAbove(),
                "rate", b.getRate())).toList());
        values.put("note", set.getNote());
        return values;
    }
}
