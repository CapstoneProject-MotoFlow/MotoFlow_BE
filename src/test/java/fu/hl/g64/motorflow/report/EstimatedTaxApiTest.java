package fu.hl.g64.motorflow.report;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.sales.SalesOrderTestData;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HKD item 7 on the database, on 13/10/2026 with the 2026 rules migration V35 writes (VAT 1%, provisional PIT 0.5%).
 * A sale of 1.2 billion on 01/03 takes the household over the exempt limit in the first quarter.
 */
class EstimatedTaxApiTest extends SalesOrderTestData {

    @Test
    void ownerSeesTheYearFromTheVatFixedOnEachOrder() throws Exception {
        long large = completedOrder(oil, 1);
        jdbc.update("UPDATE sales_order_line SET reference_price = 1200000000, actual_unit_price = 1200000000 "
                + "WHERE sales_order_id = ?", large);
        jdbc.update("UPDATE sales_order SET completed_at = '2026-03-01 10:00', vat_amount = 12000000 WHERE id = ?",
                large);
        long paid = completedOrder(pad, 2, oil, 1);   // 285,000 đ, VAT 2,850
        long other = completedOrder(oil, 1);          // 85,000 đ, VAT 850
        // A completed order without VAT (inserted before PR 2 would have fixed it).
        long withoutVat = completedOrder(pad, 1);     // 100,000 đ
        jdbc.update("UPDATE sales_order SET vat_rate = NULL, vat_amount = NULL WHERE id = ?", withoutVat);
        // A correction of the paid order: one pad not delivered, 100,000 đ back; VAT −1,000 at the order's 1%.
        long correction = id("INSERT INTO adjustment_request (adjustment_type, store_id, sales_order_id, reason, "
                + "status, requested_by, submitted_at, decided_by, decided_at, applied_at) VALUES "
                + "('DOCUMENT_CORRECTION', ?, ?, 'Giao thiếu', 'APPLIED', ?, '2026-10-13 12:00', ?, "
                + "'2026-10-13 13:00', '2026-10-13 13:00') RETURNING id", store, paid, manager.getId(), owner.getId());
        jdbc.update("INSERT INTO adjustment_amount_line (adjustment_request_id, payment_id, amount_change) "
                + "VALUES (?, (SELECT id FROM payment WHERE sales_order_id = ?), -100000)", correction, paid);
        jdbc.update("INSERT INTO stock_movement (store_id, product_id, inventory_period_id, stock_status, "
                + "quantity_change, unit_cost, value, movement_type, adjustment_request_id, performed_by, occurred_at) "
                + "VALUES (?, ?, (SELECT inventory_period_id FROM stock_movement LIMIT 1), 'AVAILABLE', 1, 60000, "
                + "60000, 'ADJUSTMENT', ?, ?, '2026-10-13 13:00')", store, pad, correction, owner.getId());

        estimatedTax(ownerToken, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.year").value(2026))
                .andExpect(jsonPath("$.asOf").value("2026-10-13"))
                .andExpect(jsonPath("$.rules.exemptLimit").value(1_000_000_000))
                .andExpect(jsonPath("$.rules.monthlyFilingLimit").value(50_000_000_000L))
                .andExpect(jsonPath("$.rules.effectiveFrom").value("2026-01-01"))
                .andExpect(jsonPath("$.rules.pitBands[*].revenueAbove",
                        contains(1_000_000_000, 3_000_000_000L, 50_000_000_000L)))
                .andExpect(jsonPath("$.rules.pitBands[*].rate", contains(15.0, 17.0, 20.0)))
                .andExpect(jsonPath("$.rules.vatRateNow").value(1.0))
                .andExpect(jsonPath("$.rules.pitPrepayRateNow").value(0.5))
                .andExpect(jsonPath("$.quarters[*].started", contains(true, true, true, true)))
                .andExpect(jsonPath("$.quarters[0].revenue").value(1_200_000_000))
                .andExpect(jsonPath("$.quarters[0].vat").value(12_000_000))
                .andExpect(jsonPath("$.quarters[0].pitPrepay").value(1_000_000))
                .andExpect(jsonPath("$.quarters[0].stores[0].storeName").value("Gia Lâm"))
                .andExpect(jsonPath("$.quarters[0].stores[0].vat").value(12_000_000))
                .andExpect(jsonPath("$.quarters[1].cumulativeRevenue").value(1_200_000_000))
                .andExpect(jsonPath("$.quarters[1].vat").value(0))
                // 285,000 + 85,000 + 100,000 − 100,000; VAT 2,850 + 850 − 1,000 (none on the order without).
                .andExpect(jsonPath("$.quarters[3].revenue").value(370_000))
                .andExpect(jsonPath("$.quarters[3].vat").value(2_700))
                .andExpect(jsonPath("$.quarters[3].pitPrepay").value(1_850))
                .andExpect(jsonPath("$.total.revenue").value(1_200_370_000))
                .andExpect(jsonPath("$.total.vat").value(12_002_700))
                .andExpect(jsonPath("$.total.pitPrepay").value(1_001_850))
                // Goods: oil 70,000 × 3, pads 60,000 × 3, less the pad back.
                .andExpect(jsonPath("$.total.cost").value(330_000))
                .andExpect(jsonPath("$.total.estimatedIncome").value(1_200_040_000))
                .andExpect(jsonPath("$.total.pitRate").value(15.0))
                .andExpect(jsonPath("$.total.pitEstimate").value(180_006_000))
                .andExpect(jsonPath("$.total.toSettle").value(179_004_150))
                .andExpect(jsonPath("$.thresholds[0].crossedOn").value("2026-03-01"))
                .andExpect(jsonPath("$.thresholds[1].crossedOn").value(nullValue()))
                .andExpect(jsonPath("$.thresholds[2].kinds", contains("PIT_BAND", "MONTHLY_FILING")))
                .andExpect(jsonPath("$.ordersWithoutVat").value(1));
        // The VAT is the VAT fixed on the orders, with the correction's.
        assertThat(jdbc.queryForObject("SELECT sum(vat_amount) FROM sales_order", Long.class))
                .isEqualTo(12_000_000L + 2_850 + 850);
        estimatedTax(ownerToken, "2026").andExpect(jsonPath("$.total.vat").value(12_002_700));
    }

    /**
     * A set Admin saves today gives its limits and bands to the whole year, while each day's provisional PIT keeps the
     * rate in force that day (plan 09/12, D5).
     */
    @Test
    void theSetInForceTodayGivesTheLimitsOfTheWholeYear() throws Exception {
        long large = completedOrder(oil, 1);
        jdbc.update("UPDATE sales_order_line SET reference_price = 2400000000, actual_unit_price = 2400000000 "
                + "WHERE sales_order_id = ?", large);
        jdbc.update("UPDATE sales_order SET completed_at = '2026-03-01 10:00', vat_amount = 24000000 WHERE id = ?",
                large);
        createUser("admin", Role.ADMIN, null);
        Map<String, Object> rules = new LinkedHashMap<>();
        rules.put("effectiveDate", TODAY.toString());
        rules.put("vatRate", 1.5);
        rules.put("pitPrepayRate", 0.6);
        rules.put("exemptLimit", 2_000_000_000L);
        rules.put("monthlyFilingLimit", 40_000_000_000L);
        rules.put("pitBands", List.of(Map.of("revenueAbove", 2_000_000_000L, "rate", 10),
                Map.of("revenueAbove", 5_000_000_000L, "rate", 12)));
        mvc.perform(post("/api/v1/tax-rules").header(HttpHeaders.AUTHORIZATION, signIn("admin"))
                .contentType(MediaType.APPLICATION_JSON).content(json(rules))).andExpect(status().isOk());

        estimatedTax(ownerToken, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.rules.effectiveFrom").value("2026-10-13"))
                .andExpect(jsonPath("$.rules.exemptLimit").value(2_000_000_000))
                .andExpect(jsonPath("$.rules.monthlyFilingLimit").value(40_000_000_000L))
                .andExpect(jsonPath("$.rules.pitBands[*].rate", contains(10.0, 12.0)))
                .andExpect(jsonPath("$.rules.vatRateNow").value(1.5))
                .andExpect(jsonPath("$.rules.pitPrepayRateNow").value(0.6))
                .andExpect(jsonPath("$.quarters[0].vat").value(24_000_000))
                // 400 million above the new limit on 01/03, at the 0.5% in force that day.
                .andExpect(jsonPath("$.quarters[0].pitPrepay").value(2_000_000))
                .andExpect(jsonPath("$.total.pitRate").value(10.0))
                // (2.4 billion − 70,000 of goods) × 10%.
                .andExpect(jsonPath("$.total.pitEstimate").value(239_993_000))
                .andExpect(jsonPath("$.thresholds[*].amount",
                        contains(2_000_000_000, 5_000_000_000L, 40_000_000_000L)))
                .andExpect(jsonPath("$.thresholds[0].crossedOn").value("2026-03-01"));
    }

    @Test
    void onlyTheOwnerAndOnlyAYearWithRules() throws Exception {
        estimatedTax(managerToken, null).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        estimatedTax(staffToken, null).andExpect(status().isForbidden());
        estimatedTax(ownerToken, "2025").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG374"))
                .andExpect(jsonPath("$.message").value("Không tính được thuế tạm tính cho năm 2025: năm chưa bắt đầu "
                        + "hoặc chưa có quy tắc thuế cho năm này."));
        estimatedTax(ownerToken, "2027").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG374"));
        // Nothing sold yet: every figure is 0.
        estimatedTax(ownerToken, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.total.revenue").value(0))
                .andExpect(jsonPath("$.total.pitRate").value(nullValue()))
                .andExpect(jsonPath("$.quarters[0].stores").isEmpty())
                .andExpect(jsonPath("$.ordersWithoutVat").value(0));
    }

    private ResultActions estimatedTax(String token, String year) throws Exception {
        var request = get("/api/v1/reports/estimated-tax").header(HttpHeaders.AUTHORIZATION, token);
        if (year != null) {
            request.param("year", year);
        }
        return mvc.perform(request);
    }
}
