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
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * E-invoice export (PM 08/12): the seller exports a completed order's data for the accountant, who issues the e-invoice
 * on MISA meInvoice; MotoFlow keeps no invoice number. The clock stands at 13/10/2026 08:00.
 */
class EInvoiceApiTest extends SalesOrderTestData {

    @Test
    void onlyASellerSeesTheDataOfACompletedOrder() throws Exception {
        long open = confirmedOrder(oil, 1);
        einvoice(managerToken, open).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG378"))
                .andExpect(jsonPath("$.message").value("Đơn bán #" + open + " chưa hoàn tất nên chưa xuất HĐĐT được."));
        // Another store learns nothing of the order, completed or not.
        einvoice(otherManagerToken, open).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        exportEInvoice(managerToken, open, buyer("0101234567")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG378"));

        long sale = completedOrder(pad, 2, oil, 1);   // 285,000 đ paid in cash
        einvoice(staffToken, sale).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        einvoice(otherManagerToken, sale).andExpect(status().isForbidden());
        exportEInvoice(staffToken, sale, buyer("0101234567")).andExpect(status().isForbidden());
        exportEInvoice(otherManagerToken, sale, buyer("0101234567")).andExpect(status().isForbidden());
        einvoice(managerToken, sale + 100).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MSG156"));

        einvoice(managerToken, sale).andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(sale))
                .andExpect(jsonPath("$.completedAt").value("2026-10-13T08:00:00"))
                .andExpect(jsonPath("$.seller.taxCode").value("0109999999"))
                .andExpect(jsonPath("$.seller.storeName").value("Gia Lâm"))
                .andExpect(jsonPath("$.buyerType").value(nullValue()))
                .andExpect(jsonPath("$.paymentMethod").value("TM"))
                .andExpect(jsonPath("$.vatRate").value(1.0))
                .andExpect(jsonPath("$.lines", hasSize(2)))
                .andExpect(jsonPath("$.lines[0].no").value(1))
                .andExpect(jsonPath("$.lines[0].sku").value("MA-PHANH-01"))
                .andExpect(jsonPath("$.lines[0].partName").value("Má phanh trước"))
                .andExpect(jsonPath("$.lines[0].quantity").value(2))
                .andExpect(jsonPath("$.lines[0].unitPrice").value(100_000))
                .andExpect(jsonPath("$.lines[0].amount").value(200_000))
                .andExpect(jsonPath("$.lines[1].sku").value("NHOT-01"))
                .andExpect(jsonPath("$.total").value(285_000))
                .andExpect(jsonPath("$.exportCount").value(0))
                .andExpect(jsonPath("$.batch").value(nullValue()))
                .andExpect(jsonPath("$.openCorrection").value(false))
                .andExpect(jsonPath("$.correctedAfterExport").value(false));
        einvoice(ownerToken, sale).andExpect(status().isOk());
    }

    @Test
    void theBuyerStartsFromTheCustomerProfileAndTheTaxCodeIsChecked() throws Exception {
        jdbc.update("UPDATE customer SET tax_code = '0101234567001' WHERE id = ?", customer);
        long sale = completedOrder(pad, 1);
        // The profile's 13 digits get their dash.
        einvoice(managerToken, sale).andExpect(jsonPath("$.prefilled").value(true))
                .andExpect(jsonPath("$.buyer.name").value("Anh Tuấn"))
                .andExpect(jsonPath("$.buyer.taxCode").value("0101234567-001"))
                .andExpect(jsonPath("$.buyer.address").value("Gia Lâm"))
                .andExpect(jsonPath("$.buyer.phone").value("0912345678"));

        for (String wrong : new String[] {"01012345678", "01012345670012", "010123456A", "0101234567-01"}) {
            exportEInvoice(managerToken, sale, buyer(wrong)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fieldErrors.taxCode").value("Mã số thuế người mua gồm 10 chữ số, 13 chữ "
                            + "số (có dấu - sau chữ số thứ 10) hoặc 12 chữ số."));
        }
        Map<String, Object> noName = buyer("0101234567");
        noName.put("name", " ");
        noName.put("email", "not-an-email");
        exportEInvoice(managerToken, sale, noName).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.name").value("Vui lòng nhập tên đơn vị mua."))
                .andExpect(jsonPath("$.fieldErrors.email").value("Email không đúng định dạng."));
        assertThat(exportCount(sale)).isZero();

        // 10 digits, 13 with or without the dash, and the 12-digit personal number of a household owner.
        exportEInvoice(managerToken, sale, buyer("0101234567")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buyer.taxCode").value("0101234567"));
        exportEInvoice(managerToken, sale, buyer(" 0101234567001 ")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buyer.taxCode").value("0101234567-001"));
        exportEInvoice(managerToken, sale, buyer("0101234567-002")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buyer.taxCode").value("0101234567-002"));
        exportEInvoice(managerToken, sale, buyer("001099012345")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buyer.taxCode").value("001099012345"))
                .andExpect(jsonPath("$.data.prefilled").value(false))
                .andExpect(jsonPath("$.data.exportCount").value(4));
    }

    @Test
    void exportingAgainCountsOnlyWhenSomethingChanged() throws Exception {
        long sale = completedOrder(pad, 2, oil, 1);
        Map<String, Object> buyer = buyer("0101234567");
        buyer.put("contact", "Chị Lan");
        buyer.put("email", "ketoan@minhan.vn");
        exportEInvoice(managerToken, sale, buyer).andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(true))
                .andExpect(jsonPath("$.changedFields", empty()))
                .andExpect(jsonPath("$.causes", empty()))
                .andExpect(jsonPath("$.warning").value(nullValue()))
                .andExpect(jsonPath("$.data.buyerType").value("COMPANY"))
                .andExpect(jsonPath("$.data.buyer.name").value("Công ty TNHH Phụ tùng Minh An"))
                .andExpect(jsonPath("$.data.buyer.contact").value("Chị Lan"))
                .andExpect(jsonPath("$.data.buyer.phone").value(nullValue()))
                .andExpect(jsonPath("$.data.exportCount").value(1))
                .andExpect(jsonPath("$.data.lastExportedBy").value("Test bm"))
                .andExpect(jsonPath("$.data.lastExportedAt").value("2026-10-13T08:00:00"));
        // The order stays COMPLETED, marked as exported in the detail and the list.
        detail(managerToken, sale).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.einvoice.exported").value(true))
                .andExpect(jsonPath("$.einvoice.buyerType").value("COMPANY"))
                .andExpect(jsonPath("$.einvoice.exportCount").value(1))
                .andExpect(jsonPath("$.einvoice.lastExportedBy").value("Test bm"))
                .andExpect(jsonPath("$.history[0].action").value("EINVOICE_EXPORTED"));
        long other = completedOrder(oil, 1);
        list(managerToken, "status", "COMPLETED").andExpect(jsonPath("$.items[*].id", contains((int) other,
                        (int) sale)))
                .andExpect(jsonPath("$.items[0].einvoiceExported").value(false))
                .andExpect(jsonPath("$.items[1].einvoiceExported").value(true));

        // The same details again: the file is only downloaded again.
        exportEInvoice(ownerToken, sale, buyer).andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(false))
                .andExpect(jsonPath("$.data.exportCount").value(1))
                .andExpect(jsonPath("$.data.lastExportedBy").value("Test bm"));

        clock.advance(Duration.ofHours(1));

        signInAll();
        buyer.put("address", "15 Quang Trung, Hà Đông, Hà Nội");
        buyer.put("reason", "Khách báo sai địa chỉ");
        exportEInvoice(ownerToken, sale, buyer).andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(true))
                .andExpect(jsonPath("$.changedFields", contains("address")))
                .andExpect(jsonPath("$.causes", contains("BUYER_CHANGED")))
                .andExpect(jsonPath("$.data.exportCount").value(2))
                .andExpect(jsonPath("$.data.lastExportedBy").value("Test owner"));
        assertThat(jdbc.queryForList("SELECT action || ':' || coalesce(old_data->>'buyer_address', '-') || '>' "
                        + "|| coalesce(new_data->>'buyer_address', '-') || ':' || coalesce(reason, '-') FROM audit_log "
                        + "WHERE entity_type = 'SALES_ORDER' AND entity_id = ? AND action LIKE '%EINVOICE%' ORDER BY id",
                String.class, sale)).containsExactly(
                "SALES_ORDER_EINVOICE_EXPORTED:->12 Trần Phú, Hà Đông, Hà Nội:-",
                "SALES_ORDER_EINVOICE_REEXPORTED:12 Trần Phú, Hà Đông, Hà Nội>15 Quang Trung, Hà Đông, Hà Nội:"
                        + "Khách báo sai địa chỉ");

        // One pad was not delivered after all; the correction is applied after the last export.
        applyCorrection(sale, "2026-10-13 09:30", 1, -100_000);
        einvoice(managerToken, sale).andExpect(jsonPath("$.correctedAfterExport").value(true))
                .andExpect(jsonPath("$.lines[0].quantity").value(1))
                .andExpect(jsonPath("$.lines[0].amount").value(100_000))
                .andExpect(jsonPath("$.total").value(185_000));
        detail(managerToken, sale).andExpect(jsonPath("$.einvoice.correctedAfterExport").value(true));
        clock.advance(Duration.ofHours(1));
        signInAll();
        buyer.remove("reason");
        exportEInvoice(managerToken, sale, buyer).andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(true))
                .andExpect(jsonPath("$.changedFields", empty()))
                .andExpect(jsonPath("$.causes", contains("CORRECTED")))
                .andExpect(jsonPath("$.data.exportCount").value(3))
                .andExpect(jsonPath("$.data.correctedAfterExport").value(false));
        exportEInvoice(managerToken, sale, buyer).andExpect(jsonPath("$.counted").value(false));
    }

    @Test
    void aCorrectionWaitingOrNothingLeftToInvoiceStopsTheExport() throws Exception {
        long sale = completedOrder(pad, 2);
        long waiting = id("INSERT INTO adjustment_request (adjustment_type, store_id, sales_order_id, reason, status, "
                + "requested_by, submitted_at) VALUES ('DOCUMENT_CORRECTION', ?, ?, 'Giao thiếu', 'PENDING', ?, "
                + "'2026-10-13 08:00') RETURNING id", store, sale, manager.getId());
        einvoice(managerToken, sale).andExpect(jsonPath("$.openCorrection").value(true));
        detail(managerToken, sale).andExpect(jsonPath("$.einvoice.openCorrection").value(true));
        exportEInvoice(managerToken, sale, buyer("0101234567")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG379"))
                .andExpect(jsonPath("$.message").value("Đơn bán #" + sale + " đang có yêu cầu điều chỉnh chưa áp "
                        + "dụng. Xử lý xong yêu cầu đó rồi mới xuất HĐĐT."));
        jdbc.update("UPDATE adjustment_request SET status = 'REJECTED', decided_by = ?, decided_at = now(), "
                + "decision_reason = 'Không đúng' WHERE id = ?", owner.getId(), waiting);

        // Both pads went back: nothing is left to invoice.
        applyCorrection(sale, "2026-10-13 07:00", 2, -200_000);
        einvoice(managerToken, sale).andExpect(jsonPath("$.lines", empty())).andExpect(jsonPath("$.total").value(0));
        exportEInvoice(managerToken, sale, buyer("0101234567")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG382"));
        assertThat(exportCount(sale)).isZero();
    }

    @Test
    void aWalkInOrderLeavesItsBatchWithAWarningAndIsExportedAgainAfterACorrection() throws Exception {
        long moved = completedOrder(pad, 1);
        long walkIn = completedOrder(pad, 2);
        long batch = id("INSERT INTO einvoice_batch (store_id, date_from, date_to, created_by, created_at) "
                + "VALUES (?, '2026-10-13', '2026-10-13', ?, '2026-10-13 08:00') RETURNING id", store, manager.getId());
        jdbc.update("UPDATE sales_order SET einvoice_buyer_type = 'CONSUMER', einvoice_batch_id = ?, "
                + "einvoice_exported_by = ?, einvoice_exported_at = '2026-10-13 08:00', einvoice_export_count = 1 "
                + "WHERE id IN (?, ?)", batch, manager.getId(), moved, walkIn);
        einvoice(managerToken, moved).andExpect(jsonPath("$.buyerType").value("CONSUMER"))
                .andExpect(jsonPath("$.prefilled").value(true))
                .andExpect(jsonPath("$.batch.id").value(batch))
                .andExpect(jsonPath("$.batch.dateFrom").value("2026-10-13"));

        // The customer comes back for an invoice with their company's tax code.
        exportEInvoice(managerToken, moved, buyer("0101234567")).andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(true))
                .andExpect(jsonPath("$.causes", contains("MOVED_FROM_BATCH")))
                .andExpect(jsonPath("$.warning").value("Đơn bán #" + moved + " đã nằm trong file khách lẻ đợt #"
                        + batch + " (13/10/2026). Nếu kế toán đã lập hóa đơn cho đơn này, báo kế toán xử lý hóa "
                        + "đơn đó."))
                .andExpect(jsonPath("$.data.buyerType").value("COMPANY"))
                .andExpect(jsonPath("$.data.batch.id").value(batch))
                .andExpect(jsonPath("$.data.exportCount").value(2));
        consumerReexport(managerToken, moved).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG383"));
        long notExported = completedOrder(oil, 1);
        consumerReexport(managerToken, notExported).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG383"));
        consumerReexport(otherManagerToken, walkIn).andExpect(status().isForbidden());

        // Nothing changed since the batch: only downloaded again.
        consumerReexport(managerToken, walkIn).andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(false))
                .andExpect(jsonPath("$.data.exportCount").value(1));
        applyCorrection(walkIn, "2026-10-13 09:00", 1, -100_000);
        clock.advance(Duration.ofHours(2));
        signInAll();
        consumerReexport(ownerToken, walkIn).andExpect(status().isOk())
                .andExpect(jsonPath("$.counted").value(true))
                .andExpect(jsonPath("$.causes", contains("CORRECTED")))
                .andExpect(jsonPath("$.data.buyerType").value("CONSUMER"))
                .andExpect(jsonPath("$.data.total").value(100_000))
                .andExpect(jsonPath("$.data.exportCount").value(2))
                .andExpect(jsonPath("$.data.lastExportedBy").value("Test owner"));
        assertThat(jdbc.queryForObject("SELECT einvoice_buyer_name FROM sales_order WHERE id = ?", String.class,
                walkIn)).isNull();
    }

    @Test
    void thePaymentMethodComesFromTheVerifiedMoneyAndTheDepositTaken() throws Exception {
        long transfer = confirmedOrder(pad, 1);
        pay(transfer, "BANK_TRANSFER", 100_000).andExpect(jsonPath("$.completed").value(true));
        einvoice(managerToken, transfer).andExpect(jsonPath("$.paymentMethod").value("CK"));

        long both = confirmedOrder(pad, 2);
        pay(both, "CASH", 50_000).andExpect(jsonPath("$.completed").value(false));
        pay(both, "BANK_TRANSFER", 150_000).andExpect(jsonPath("$.completed").value(true));
        einvoice(managerToken, both).andExpect(jsonPath("$.paymentMethod").value("TM/CK"));

        jdbc.update("UPDATE customer SET credit_status = 'ELIGIBLE' WHERE id = ?", customer);
        long credit = confirmedOrder(pad, 1);
        mvc.perform(post("/api/v1/sales-orders/" + credit + "/credit").header(HttpHeaders.AUTHORIZATION, managerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("version", 1,
                                "creditAmount", 100_000, "dueDate", TODAY.plusDays(30).toString(),
                                "customerAgreed", true))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        einvoice(managerToken, credit).andExpect(jsonPath("$.paymentMethod").value("TM/CK"));

        // Paid in cash, with a deposit sent by bank transfer to the waiting order it was split from.
        long cash = completedOrder(oil, 1);
        long waiting = createOrder(pad, 1);
        jdbc.update("INSERT INTO payment (payment_type, sales_order_id, amount, payment_method, status, recorded_by, "
                + "recorded_at, verified_by, verified_at, transaction_reference) VALUES ('DEPOSIT', ?, 50000, "
                + "'BANK_TRANSFER', 'VERIFIED', ?, '2026-10-12 09:00', ?, '2026-10-12 09:00', 'FT-COC-1')", waiting,
                manager.getId(), manager.getId());
        einvoice(managerToken, cash).andExpect(jsonPath("$.paymentMethod").value("TM"));
        jdbc.update("UPDATE sales_order SET split_from_order_id = ?, deposit_applied_amount = 50000, "
                + "deposit_applied_at = '2026-10-13 07:00' WHERE id = ?", waiting, cash);
        einvoice(managerToken, cash).andExpect(jsonPath("$.paymentMethod").value("TM/CK"));
    }

    @Test
    void theDailyListShowsTheCompletedOrdersAndWhetherTheyWereExported() throws Exception {
        long first = completedOrder(pad, 2);
        long exported = completedOrder(oil, 1);
        long elsewhere = completedOrder(pad, 1);
        long lastYear = completedOrder(pad, 1);
        jdbc.update("UPDATE sales_order SET store_id = ? WHERE id = ?", otherStore, elsewhere);
        jdbc.update("UPDATE sales_order SET completed_at = '2025-12-31 10:00' WHERE id = ?", lastYear);
        jdbc.update("UPDATE sales_order SET completed_at = '2026-10-13 07:30' WHERE id = ?", first);
        exportEInvoice(managerToken, exported, buyer("0101234567")).andExpect(status().isOk());
        applyCorrection(first, "2026-10-13 07:45", 1, -100_000);

        report(managerToken, "").andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value("2026-10-13"))
                .andExpect(jsonPath("$.to").value("2026-10-13"))
                .andExpect(jsonPath("$.startDate").value("2026-01-01"))
                .andExpect(jsonPath("$.storeId").value(store))
                .andExpect(jsonPath("$.rows[*].orderId", contains((int) first, (int) exported)))
                .andExpect(jsonPath("$.rows[0].buyerType").value(nullValue()))
                .andExpect(jsonPath("$.rows[0].amount").value(100_000))
                .andExpect(jsonPath("$.rows[0].correctedAfterExport").value(false))
                .andExpect(jsonPath("$.rows[0].storeName").value("Gia Lâm"))
                .andExpect(jsonPath("$.rows[1].buyerType").value("COMPANY"))
                .andExpect(jsonPath("$.rows[1].buyerTaxCode").value("0101234567"))
                .andExpect(jsonPath("$.rows[1].exportCount").value(1))
                .andExpect(jsonPath("$.rows[1].lastExportedAt").value("2026-10-13T08:00:00"))
                .andExpect(jsonPath("$.rows[1].amount").value(85_000))
                .andExpect(jsonPath("$.rows[1].vatRate").value(1.0))
                .andExpect(jsonPath("$.totals.orders").value(2))
                .andExpect(jsonPath("$.totals.exported").value(1))
                .andExpect(jsonPath("$.totals.notExported").value(1))
                .andExpect(jsonPath("$.totals.amount").value(185_000));
        report(managerToken, "?exported=true").andExpect(jsonPath("$.rows[*].orderId", contains((int) exported)));
        report(managerToken, "?exported=false").andExpect(jsonPath("$.rows[*].orderId", contains((int) first)));
        report(ownerToken, "").andExpect(jsonPath("$.storeId").value(nullValue()))
                .andExpect(jsonPath("$.totals.orders").value(3));
        report(ownerToken, "?storeId=" + otherStore).andExpect(jsonPath("$.rows[*].orderId",
                contains((int) elsewhere)));
        report(managerToken, "?storeId=" + otherStore).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        report(staffToken, "").andExpect(status().isForbidden());

        // Never before the start day; at most 31 days.
        report(managerToken, "?from=2025-12-20&to=2026-01-05").andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value("2026-01-01"))
                .andExpect(jsonPath("$.rows", empty()));
        report(managerToken, "?from=2026-09-13&to=2026-10-13").andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.orders").value(2));
        report(managerToken, "?from=2026-09-12&to=2026-10-13").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG264"))
                .andExpect(jsonPath("$.message").value("Khoảng ngày không hợp lệ. Ngày bắt đầu không được sau ngày "
                        + "kết thúc và khoảng ngày tối đa 31 ngày."));

        // A correction applied after the export is flagged.
        applyCorrection(exported, "2026-10-13 09:00", 1, -85_000);
        report(managerToken, "?exported=true").andExpect(jsonPath("$.rows[0].correctedAfterExport").value(true))
                .andExpect(jsonPath("$.rows[0].amount").value(0));
    }

    private ResultActions einvoice(String token, long order) throws Exception {
        return mvc.perform(get("/api/v1/sales-orders/" + order + "/einvoice").header(HttpHeaders.AUTHORIZATION, token));
    }

    private ResultActions consumerReexport(String token, long order) throws Exception {
        return mvc.perform(post("/api/v1/sales-orders/" + order + "/einvoice/consumer-reexport")
                .header(HttpHeaders.AUTHORIZATION, token));
    }

    private ResultActions report(String token, String query) throws Exception {
        return mvc.perform(get("/api/v1/reports/einvoices" + query).header(HttpHeaders.AUTHORIZATION, token));
    }

    private ResultActions pay(long order, String method, long amount) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount", amount);
        body.put("paymentMethod", method);
        body.put("verified", true);
        body.put("expectedPayable", moneyNow(order, "payableNow"));
        if ("BANK_TRANSFER".equals(method)) {
            body.put("transactionReference", "FT" + System.nanoTime());
        }
        return mvc.perform(post("/api/v1/sales-orders/" + order + "/payments")
                .header(HttpHeaders.AUTHORIZATION, managerToken).contentType(MediaType.APPLICATION_JSON)
                .content(json(body))).andExpect(status().isOk());
    }

    /** An applied correction putting {@code pads} undelivered pads back to stock, {@code money} off the order. */
    private void applyCorrection(long order, String appliedAt, int pads, long money) {
        long request = id("INSERT INTO adjustment_request (adjustment_type, store_id, sales_order_id, reason, status, "
                + "requested_by, submitted_at, decided_by, decided_at, applied_at) VALUES ('DOCUMENT_CORRECTION', ?, ?, "
                + "'Giao thiếu', 'APPLIED', ?, CAST(? AS TIMESTAMP), ?, CAST(? AS TIMESTAMP), CAST(? AS TIMESTAMP)) "
                + "RETURNING id", store, order, manager.getId(), appliedAt, owner.getId(), appliedAt, appliedAt);
        long product = jdbc.queryForObject("SELECT product_id FROM sales_order_line WHERE sales_order_id = ? "
                + "ORDER BY line_no LIMIT 1", Long.class, order);
        long period = id("SELECT inventory_period_id FROM stock_movement LIMIT 1");
        jdbc.update("INSERT INTO stock_movement (store_id, product_id, inventory_period_id, stock_status, "
                + "quantity_change, unit_cost, value, movement_type, adjustment_request_id, performed_by, occurred_at) "
                + "VALUES (?, ?, ?, 'AVAILABLE', ?, 60000, ?, 'ADJUSTMENT', ?, ?, CAST(? AS TIMESTAMP))", store,
                product, period, pads, pads * 60_000L, request, owner.getId(), appliedAt);
        long payment = id("SELECT min(id) FROM payment WHERE sales_order_id = ?", order);
        jdbc.update("INSERT INTO adjustment_amount_line (adjustment_request_id, payment_id, amount_change) "
                + "VALUES (?, ?, ?)", request, payment, money);
    }

    private int exportCount(long order) {
        return jdbc.queryForObject("SELECT einvoice_export_count FROM sales_order WHERE id = ?", Integer.class, order);
    }
}
