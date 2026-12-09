package fu.hl.g64.motorflow.tax;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.support.ApiTestUsers;
import fu.hl.g64.motorflow.support.QueryCounter;
import fu.hl.g64.motorflow.tax.helper.TaxRules;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Household tax rules (HKD item 3): Admin saves whole sets from a day, Owner views them, and the set in force gives
 * the VAT rate fixed on orders. The clock starts on 13/10/2026 at 08:00 Vietnam time.
 */
class TaxRuleApiTest extends ApiTestUsers {

    private static final LocalDate TODAY = LocalDate.of(2026, 10, 13);
    private static final long BILLION = 1_000_000_000L;

    @Autowired
    private TaxRules taxRules;
    @Autowired
    private QueryCounter queries;

    private String adminToken;
    private String ownerToken;
    private String managerToken;
    private String staffToken;

    @BeforeEach
    void createUsers() throws Exception {
        resetDatabaseAndClock();
        long store = createStore("Gia Lâm");
        createUser("admin", Role.ADMIN, null);
        createUser("owner", Role.OWNER, null);
        createUser("bm", Role.BRANCH_MANAGER, store);
        createUser("staff", Role.STAFF, store);
        signInAll();
    }

    @Test
    void theRulesOf2026ApplyUntilAdminSavesASet() throws Exception {
        rules(adminToken).andExpect(status().isOk())
                .andExpect(jsonPath("$.current.effectiveFrom").value("2026-01-01"))
                .andExpect(jsonPath("$.current.effectiveTo").doesNotExist())
                .andExpect(jsonPath("$.current.state").value("ACTIVE"))
                .andExpect(jsonPath("$.current.vatRate").value(1.0))
                .andExpect(jsonPath("$.current.pitPrepayRate").value(0.5))
                .andExpect(jsonPath("$.current.exemptLimit").value(BILLION))
                .andExpect(jsonPath("$.current.monthlyFilingLimit").value(50 * BILLION))
                .andExpect(jsonPath("$.current.pitBands", hasSize(3)))
                .andExpect(jsonPath("$.current.pitBands[0].revenueAbove").value(BILLION))
                .andExpect(jsonPath("$.current.pitBands[1].revenueAbove").value(3 * BILLION))
                .andExpect(jsonPath("$.current.pitBands[2].revenueAbove").value(50 * BILLION))
                .andExpect(jsonPath("$.current.pitBands[*].rate", contains(15.0, 17.0, 20.0)))
                // Written by the system from the law, not by a user.
                .andExpect(jsonPath("$.current.setById").doesNotExist())
                .andExpect(jsonPath("$.current.setByName").doesNotExist())
                .andExpect(jsonPath("$.scheduled").doesNotExist())
                .andExpect(jsonPath("$.history", hasSize(1)));
        rules(ownerToken).andExpect(status().isOk()).andExpect(jsonPath("$.current.vatRate").value(1.0));

        assertThat(taxRules.vatRate(LocalDateTime.now(clock))).isEqualByComparingTo("1");
        assertThat(taxRules.pitPrepayRate(TODAY)).isEqualByComparingTo("0.5");
        assertThat(taxRules.rulesInForce(LocalDate.of(2025, 12, 31))).isEmpty();
        // Read from the cache once loaded.
        queries.reset();
        taxRules.vatRate(LocalDateTime.now(clock));
        assertThat(queries.prepared()).isZero();
    }

    @Test
    void aSetForTodayAppliesAtOnceAndSavingTodayAgainReplacesIt() throws Exception {
        assertThat(taxRules.vatRate(LocalDateTime.now(clock))).isEqualByComparingTo("1");

        save(adminToken, rules(TODAY, "2", bands2026())).andExpect(status().isOk())
                .andExpect(jsonPath("$.current.effectiveFrom").value("2026-10-13"))
                .andExpect(jsonPath("$.current.vatRate").value(2.0))
                .andExpect(jsonPath("$.current.setByName").value("Test admin"))
                .andExpect(jsonPath("$.current.setAt").value("2026-10-13T08:00:00"))
                .andExpect(jsonPath("$.history[*].state", contains("ACTIVE", "SUPERSEDED")))
                .andExpect(jsonPath("$.history[1].effectiveTo").value("2026-10-13"));
        // The cached rules are dropped once the set is saved.
        assertThat(taxRules.vatRate(LocalDateTime.now(clock))).isEqualByComparingTo("2");

        Map<String, Object> corrected = rules(TODAY, "1.5", bands2026());
        corrected.put("note", "  Sửa thuế suất nhập nhầm  ");
        save(adminToken, corrected).andExpect(status().isOk())
                .andExpect(jsonPath("$.current.vatRate").value(1.5))
                .andExpect(jsonPath("$.current.note").value("Sửa thuế suất nhập nhầm"))
                .andExpect(jsonPath("$.history", hasSize(2)));
        assertThat(taxRules.vatRate(LocalDateTime.now(clock))).isEqualByComparingTo("1.5");
        // The replaced set's bands went with it.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tax_pit_band", Long.class)).isEqualTo(6);
        assertThat(jdbc.queryForList("SELECT action FROM audit_log WHERE entity_type = 'TAX_RULE_SET' ORDER BY id",
                String.class)).containsExactly("TAX_RULES_SET", "TAX_RULES_SET");
        assertThat(jdbc.queryForObject("SELECT (old_data -> 'replaced' -> 0 ->> 'vat_rate')::numeric FROM audit_log "
                + "WHERE old_data IS NOT NULL", BigDecimal.class)).isEqualByComparingTo("2");
    }

    @Test
    void aSetForALaterDayWaitsForItAndReplacesTheOneWaiting() throws Exception {
        save(adminToken, rules(LocalDate.of(2026, 10, 20), "2", bands2026())).andExpect(status().isOk())
                .andExpect(jsonPath("$.current.effectiveFrom").value("2026-01-01"))
                .andExpect(jsonPath("$.scheduled.effectiveFrom").value("2026-10-20"))
                .andExpect(jsonPath("$.scheduled.state").value("SCHEDULED"));
        save(adminToken, rules(LocalDate.of(2026, 10, 18), "3", bands2026())).andExpect(status().isOk())
                .andExpect(jsonPath("$.scheduled.effectiveFrom").value("2026-10-18"))
                .andExpect(jsonPath("$.scheduled.vatRate").value(3.0))
                .andExpect(jsonPath("$.history", hasSize(2)));
        // A set for today leaves the one waiting in place.
        save(adminToken, rules(TODAY, "1.5", bands2026())).andExpect(status().isOk())
                .andExpect(jsonPath("$.current.vatRate").value(1.5))
                .andExpect(jsonPath("$.scheduled.effectiveFrom").value("2026-10-18"))
                .andExpect(jsonPath("$.history[*].state", contains("SCHEDULED", "ACTIVE", "SUPERSEDED")));
        assertThat(taxRules.vatRate(LocalDateTime.now(clock))).isEqualByComparingTo("1.5");
        assertThat(jdbc.queryForList("SELECT old_data -> 'replaced' -> 0 ->> 'effective_from' FROM audit_log "
                + "WHERE old_data IS NOT NULL", String.class)).containsExactly("2026-10-20");

        today(LocalDate.of(2026, 10, 18));
        rules(adminToken)
                .andExpect(jsonPath("$.current.vatRate").value(3.0))
                .andExpect(jsonPath("$.scheduled").doesNotExist())
                .andExpect(jsonPath("$.history[*].state", contains("ACTIVE", "SUPERSEDED", "SUPERSEDED")))
                .andExpect(jsonPath("$.history[1].effectiveTo").value("2026-10-18"));
        // The cached set starts on its day without a save; an earlier moment still finds the set of its day.
        assertThat(taxRules.vatRate(LocalDateTime.now(clock))).isEqualByComparingTo("3");
        assertThat(taxRules.vatRate(LocalDateTime.of(2026, 10, 17, 23, 59))).isEqualByComparingTo("1.5");
        assertThat(taxRules.vatRate(LocalDateTime.of(2026, 10, 12, 12, 0))).isEqualByComparingTo("1");
    }

    @Test
    void aSetIsCheckedBeforeAnythingIsSaved() throws Exception {
        // MSG385: the first band starts at the exempt limit, and each band above the one before.
        save(adminToken, rules(TODAY, "1", List.of(band(2 * BILLION, 15), band(3 * BILLION, 17))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG385"));
        save(adminToken, rules(TODAY, "1", List.of(band(BILLION, 15), band(50 * BILLION, 20), band(3 * BILLION, 17))))
                .andExpect(jsonPath("$.code").value("MSG385"));
        save(adminToken, rules(TODAY, "1", List.of(band(BILLION, 15), band(BILLION, 17))))
                .andExpect(jsonPath("$.code").value("MSG385"));
        save(adminToken, rules(TODAY.minusDays(1), "1", bands2026()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG125"));

        save(adminToken, rules(TODAY, "100.5", bands2026()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG02"))
                .andExpect(jsonPath("$.fieldErrors.vatRate").value("Tỷ lệ phải từ 0 đến 100%."));
        save(adminToken, rules(TODAY, "1", List.of(band(BILLION, 0))))
                .andExpect(jsonPath("$.fieldErrors['pitBands[0].rate']")
                        .value("Thuế suất của bậc phải lớn hơn 0 và tối đa 100%."));
        save(adminToken, rules(TODAY, "1", List.of()))
                .andExpect(jsonPath("$.fieldErrors.pitBands").value("Cần từ 1 đến 10 bậc thuế TNCN."));
        List<Map<String, Object>> eleven = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            eleven.add(band((i + 1) * BILLION, 10 + i));
        }
        save(adminToken, rules(TODAY, "1", eleven))
                .andExpect(jsonPath("$.fieldErrors.pitBands").value("Cần từ 1 đến 10 bậc thuế TNCN."));
        Map<String, Object> noLimit = rules(TODAY, "1", bands2026());
        noLimit.remove("exemptLimit");
        save(adminToken, noLimit)
                .andExpect(jsonPath("$.fieldErrors.exemptLimit").value("Vui lòng nhập ngưỡng doanh thu miễn thuế."));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM tax_rule_set", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE entity_type = 'TAX_RULE_SET'",
                Long.class)).isZero();
    }

    @Test
    void onlyAdminSavesTheRulesAndOnlyAdminAndOwnerSeeThem() throws Exception {
        save(ownerToken, rules(TODAY, "2", bands2026()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        save(managerToken, rules(TODAY, "2", bands2026())).andExpect(status().isForbidden());
        rules(managerToken).andExpect(status().isForbidden());
        rules(staffToken).andExpect(status().isForbidden());
        rules(ownerToken).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tax_rule_set", Long.class)).isEqualTo(1);
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    private void signInAll() throws Exception {
        adminToken = signIn("admin");
        ownerToken = signIn("owner");
        managerToken = signIn("bm");
        staffToken = signIn("staff");
    }

    /** Moves the clock to 08:00 Vietnam time of {@code day} and signs everyone in again, as access tokens expire. */
    private void today(LocalDate day) throws Exception {
        clock.set(Instant.parse(day + "T01:00:00Z"));
        signInAll();
    }

    /** A set with the 2026 limits and the given VAT rate and bands, from {@code from}. */
    private static Map<String, Object> rules(LocalDate from, String vatRate, List<Map<String, Object>> bands) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("effectiveDate", from.toString());
        body.put("vatRate", new BigDecimal(vatRate));
        body.put("pitPrepayRate", new BigDecimal("0.5"));
        body.put("exemptLimit", BILLION);
        body.put("monthlyFilingLimit", 50 * BILLION);
        body.put("pitBands", bands);
        return body;
    }

    private static List<Map<String, Object>> bands2026() {
        return List.of(band(BILLION, 15), band(3 * BILLION, 17), band(50 * BILLION, 20));
    }

    private static Map<String, Object> band(long revenueAbove, int rate) {
        return Map.of("revenueAbove", revenueAbove, "rate", rate);
    }

    private ResultActions rules(String token) throws Exception {
        return mvc.perform(get("/api/v1/tax-rules").header(HttpHeaders.AUTHORIZATION, token));
    }

    private ResultActions save(String token, Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/v1/tax-rules").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content(json(body)));
    }
}
