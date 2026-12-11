package fu.hl.g64.motorflow.sales;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * E-invoice export for an individual buyer who gives their name (PM 11/12): exported on its own like a buyer with a
 * tax code, only the name required, never put into a walk-in batch. The clock stands at 13/10/2026 08:00.
 */
class EInvoiceIndividualApiTest extends SalesOrderTestData {

    @Test
    void aNameIsEnoughAndTheOtherDetailsAreChecked() throws Exception {
        long sale = completedOrder(pad, 2, oil, 1);
        exportIndividual(managerToken, sale, individual()).andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(true))
                .andExpect(jsonPath("$.causes", empty()))
                .andExpect(jsonPath("$.data.buyerType").value("INDIVIDUAL"))
                .andExpect(jsonPath("$.data.prefilled").value(false))
                .andExpect(jsonPath("$.data.buyer.name").value("Nguyễn Văn An"))
                .andExpect(jsonPath("$.data.buyer.taxCode").value(nullValue()))
                .andExpect(jsonPath("$.data.buyer.address").value(nullValue()))
                .andExpect(jsonPath("$.data.buyer.contact").value(nullValue()))
                .andExpect(jsonPath("$.data.exportCount").value(1));
        assertThat(jdbc.queryForObject("SELECT new_data->>'buyer_type' FROM audit_log WHERE entity_type = 'SALES_ORDER' "
                + "AND entity_id = ? AND action = 'SALES_ORDER_EINVOICE_EXPORTED'", String.class, sale))
                .isEqualTo("INDIVIDUAL");
        detail(managerToken, sale).andExpect(jsonPath("$.einvoice.buyerType").value("INDIVIDUAL"))
                .andExpect(jsonPath("$.einvoice.exported").value(true));
        // The saved buyer comes back, not the customer profile.
        einvoice(managerToken, sale).andExpect(jsonPath("$.buyerType").value("INDIVIDUAL"))
                .andExpect(jsonPath("$.prefilled").value(false))
                .andExpect(jsonPath("$.buyer.name").value("Nguyễn Văn An"));

        // Every detail: a 12-digit personal number, address, phone and email.
        long full = completedOrder(pad, 1);
        Map<String, Object> buyer = individual();
        buyer.put("taxCode", " 001099012345 ");
        buyer.put("address", "Mai Dịch, Cầu Giấy, Hà Nội");
        buyer.put("phone", "0983555666");
        buyer.put("email", "an.nv@gmail.com");
        exportIndividual(managerToken, full, buyer).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buyer.taxCode").value("001099012345"))
                .andExpect(jsonPath("$.data.buyer.address").value("Mai Dịch, Cầu Giấy, Hà Nội"))
                .andExpect(jsonPath("$.data.buyer.phone").value("0983555666"))
                .andExpect(jsonPath("$.data.buyer.email").value("an.nv@gmail.com"));
        // A 10-digit personal tax code.
        long tenDigits = completedOrder(pad, 1);
        buyer.put("taxCode", "8012345678");
        exportIndividual(ownerToken, tenDigits, buyer).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buyer.taxCode").value("8012345678"));

        long refused = completedOrder(pad, 1);
        Map<String, Object> noName = individual();
        noName.put("name", " ");
        exportIndividual(managerToken, refused, noName).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.name").value("Vui lòng nhập họ tên người mua."));
        for (String wrong : new String[] {"01012345678", "0101234567-001", "0101234567001", "00109901234A"}) {
            Map<String, Object> wrongCode = individual();
            wrongCode.put("taxCode", wrong);
            exportIndividual(managerToken, refused, wrongCode).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fieldErrors.taxCode").value("Số định danh cá nhân gồm 12 chữ số, hoặc "
                            + "mã số thuế cá nhân gồm 10 chữ số."));
        }
        Map<String, Object> longName = individual();
        longName.put("name", "A".repeat(401));
        exportIndividual(managerToken, refused, longName).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.name").value("Họ tên người mua tối đa 400 ký tự."));
        assertThat(exportCount(refused)).isZero();
        longName.put("name", "A".repeat(400));
        exportIndividual(managerToken, refused, longName).andExpect(status().isOk());
    }

    @Test
    void onlyTheSellerExportsACompletedOrderWithNoCorrectionWaiting() throws Exception {
        long open = confirmedOrder(oil, 1);
        exportIndividual(managerToken, open, individual()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG378"));
        long sale = completedOrder(pad, 1);
        exportIndividual(staffToken, sale, individual()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        exportIndividual(otherManagerToken, sale, individual()).andExpect(status().isForbidden());
        jdbc.update("INSERT INTO adjustment_request (adjustment_type, store_id, sales_order_id, reason, status, "
                + "requested_by, submitted_at) VALUES ('DOCUMENT_CORRECTION', ?, ?, 'Giao thiếu', 'PENDING', ?, "
                + "'2026-10-13 08:00')", store, sale, manager.getId());
        exportIndividual(managerToken, sale, individual()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG379"));
        assertThat(exportCount(sale)).isZero();
    }

    @Test
    void theSameDetailsAgainCountNothingAndAChangeIsRecordedWithItsReason() throws Exception {
        long sale = completedOrder(pad, 1);
        exportIndividual(managerToken, sale, individual()).andExpect(status().isOk());
        exportIndividual(managerToken, sale, individual()).andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(false))
                .andExpect(jsonPath("$.data.exportCount").value(1));

        clock.advance(Duration.ofHours(1));
        signInAll();
        Map<String, Object> buyer = individual();
        buyer.put("phone", "0983555666");
        buyer.put("reason", "Khách bổ sung số điện thoại");
        exportIndividual(managerToken, sale, buyer).andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(true))
                .andExpect(jsonPath("$.changedFields", contains("phone")))
                .andExpect(jsonPath("$.causes", contains("BUYER_CHANGED")))
                .andExpect(jsonPath("$.data.exportCount").value(2));
        assertThat(jdbc.queryForList("SELECT action || ':' || coalesce(new_data->>'buyer_phone', '-') || ':' "
                        + "|| coalesce(new_data->>'buyer_type', '-') || ':' || coalesce(reason, '-') FROM audit_log "
                        + "WHERE entity_type = 'SALES_ORDER' AND entity_id = ? AND action LIKE '%EINVOICE%' ORDER BY id",
                String.class, sale)).containsExactly("SALES_ORDER_EINVOICE_EXPORTED:-:INDIVIDUAL:-",
                "SALES_ORDER_EINVOICE_REEXPORTED:0983555666:INDIVIDUAL:Khách bổ sung số điện thoại");
    }

    @Test
    void aBuyerWithATaxCodeAndAnIndividualSwitchBothWays() throws Exception {
        long sale = completedOrder(pad, 1);
        Map<String, Object> company = buyer("0101234567");
        company.put("contact", "Chị Lan");
        exportEInvoice(managerToken, sale, company).andExpect(status().isOk());

        clock.advance(Duration.ofHours(1));
        signInAll();
        exportIndividual(managerToken, sale, individual()).andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(true))
                .andExpect(jsonPath("$.causes", containsInAnyOrder("BUYER_CHANGED", "TYPE_CHANGED")))
                .andExpect(jsonPath("$.data.buyerType").value("INDIVIDUAL"))
                .andExpect(jsonPath("$.data.buyer.contact").value(nullValue()))
                .andExpect(jsonPath("$.data.exportCount").value(2));
        assertThat(jdbc.queryForObject("SELECT old_data->>'buyer_type' || '>' || (new_data->>'buyer_type') FROM "
                        + "audit_log WHERE entity_type = 'SALES_ORDER' AND entity_id = ? ORDER BY id DESC LIMIT 1",
                String.class, sale)).isEqualTo("COMPANY>INDIVIDUAL");

        // Back to the company with the same name, tax code and address as the individual export had: only the type changes.
        clock.advance(Duration.ofHours(1));
        signInAll();
        Map<String, Object> same = buyer(null);
        same.put("name", "Nguyễn Văn An");
        same.put("taxCode", "001099012345");
        same.put("address", "Mai Dịch, Cầu Giấy, Hà Nội");
        Map<String, Object> withCode = individual();
        withCode.put("taxCode", "001099012345");
        withCode.put("address", "Mai Dịch, Cầu Giấy, Hà Nội");
        exportIndividual(managerToken, sale, withCode).andExpect(jsonPath("$.counted").value(true));
        exportEInvoice(managerToken, sale, same).andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(true))
                .andExpect(jsonPath("$.changedFields", empty()))
                .andExpect(jsonPath("$.causes", contains("TYPE_CHANGED")))
                .andExpect(jsonPath("$.data.buyerType").value("COMPANY"))
                .andExpect(jsonPath("$.data.exportCount").value(4));
    }

    @Test
    void aWalkInOrderMovesOutOfItsBatchAndIsNeverBatchedAgain() throws Exception {
        long moved = completedOrder(pad, 1);
        long walkIn = completedOrder(pad, 2);
        long batch = batch(managerToken, store, "2026-10-13", "2026-10-13", moved, walkIn);
        clock.advance(Duration.ofHours(1));
        signInAll();
        exportIndividual(managerToken, moved, individual()).andExpect(status().isOk())
                .andExpect(jsonPath("$.causes", contains("MOVED_FROM_BATCH")))
                .andExpect(jsonPath("$.warning").value("Đơn bán #" + moved + " đã nằm trong file khách lẻ đợt #"
                        + batch + " (13/10/2026). Nếu kế toán đã lập hóa đơn cho đơn này, báo kế toán xử lý hóa "
                        + "đơn đó."))
                .andExpect(jsonPath("$.data.buyerType").value("INDIVIDUAL"))
                .andExpect(jsonPath("$.data.batch.id").value(batch))
                .andExpect(jsonPath("$.data.exportCount").value(2));
        // The batch file still lists the order, with when it moved.
        mvc.perform(get("/api/v1/einvoice-batches/" + batch).header(HttpHeaders.AUTHORIZATION, managerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orders[0].orderId").value(moved))
                .andExpect(jsonPath("$.orders[0].buyerType").value("INDIVIDUAL"))
                .andExpect(jsonPath("$.orders[0].switchedToCompanyAt").value("2026-10-13T09:00:00"));

        // An order exported for an individual is not taken into a new batch.
        long named = completedOrder(oil, 1);
        long plain = completedOrder(oil, 1);
        exportIndividual(managerToken, named, individual()).andExpect(status().isOk());
        String body = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/v1/einvoice-batches").header(HttpHeaders.AUTHORIZATION, managerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("storeId", store, "from", "2026-10-13", "to", "2026-10-13",
                                "orderIds", new long[] {named, plain}))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orders[*].orderId", contains((int) plain)))
                .andExpect(jsonPath("$.skipped[0].orderId").value(named))
                .andExpect(jsonPath("$.skipped[0].reason").value("ALREADY_EXPORTED"))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).isNotBlank();
        assertThat(jdbc.queryForObject("SELECT einvoice_buyer_type FROM sales_order WHERE id = ?", String.class,
                named)).isEqualTo("INDIVIDUAL");
    }

    @Test
    void theDailyListShowsTheIndividualBuyer() throws Exception {
        long sale = completedOrder(pad, 1);
        Map<String, Object> buyer = individual();
        buyer.put("taxCode", "001099012345");
        exportIndividual(managerToken, sale, buyer).andExpect(status().isOk());
        mvc.perform(get("/api/v1/reports/einvoices?exported=true").header(HttpHeaders.AUTHORIZATION, managerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0].orderId").value(sale))
                .andExpect(jsonPath("$.rows[0].buyerType").value("INDIVIDUAL"))
                .andExpect(jsonPath("$.rows[0].buyerName").value("Nguyễn Văn An"))
                .andExpect(jsonPath("$.rows[0].buyerTaxCode").value("001099012345"));
    }

    private static Map<String, Object> individual() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "Nguyễn Văn An");
        return body;
    }

    private ResultActions exportIndividual(String token, long order, Map<String, Object> buyer) throws Exception {
        return mvc.perform(put("/api/v1/sales-orders/" + order + "/einvoice/individual")
                .header(HttpHeaders.AUTHORIZATION, token).contentType(MediaType.APPLICATION_JSON).content(json(buyer)));
    }

    private ResultActions einvoice(String token, long order) throws Exception {
        return mvc.perform(get("/api/v1/sales-orders/" + order + "/einvoice").header(HttpHeaders.AUTHORIZATION, token));
    }

    private int exportCount(long order) {
        return jdbc.queryForObject("SELECT einvoice_export_count FROM sales_order WHERE id = ?", Integer.class, order);
    }
}
