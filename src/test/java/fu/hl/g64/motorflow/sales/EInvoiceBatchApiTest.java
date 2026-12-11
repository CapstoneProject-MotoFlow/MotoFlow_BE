package fu.hl.g64.motorflow.sales;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * E-invoice export (PM 08/12), walk-in customers: the completed orders of a store and days that the seller ticks go
 * into one batch for the accountant. The clock stands at 13/10/2026 08:00; the e-invoice list starts on 01/01/2026.
 */
class EInvoiceBatchApiTest extends SalesOrderTestData {

    @Test
    void aBatchTakesTheTickedWalkInOrdersOfTheDaysOnlyOnce() throws Exception {
        long first = completedOrder(pad, 2, oil, 1);
        long second = completedOrder(oil, 2);
        long unticked = completedOrder(pad, 1);
        long company = completedOrder(pad, 1);
        exportEInvoice(managerToken, company, buyer("0101234567")).andExpect(status().isOk());
        long waiting = completedOrder(pad, 1);
        jdbc.update("INSERT INTO adjustment_request (adjustment_type, store_id, sales_order_id, reason, status, "
                + "requested_by, submitted_at) VALUES ('DOCUMENT_CORRECTION', ?, ?, 'Giao thiếu', 'PENDING', ?, "
                + "'2026-10-13 08:00')", store, waiting, manager.getId());
        long returned = completedOrder(pad, 1);
        applyCorrection(returned, "2026-10-13 07:00", 1, -100_000);
        long elsewhere = completedOrder(pad, 1);
        jdbc.update("UPDATE sales_order SET store_id = ? WHERE id = ?", otherStore, elsewhere);
        long yesterday = completedOrder(pad, 1);
        jdbc.update("UPDATE sales_order SET completed_at = '2026-10-12 17:00' WHERE id = ?", yesterday);

        // Ticked orders of another store or day are ignored; one exported with a tax code is listed.
        create(managerToken, store, "2026-10-13", "2026-10-13", first, second, company, waiting, returned, elsewhere,
                yesterday).andExpect(status().isCreated())
                .andExpect(jsonPath("$.storeId").value(store))
                .andExpect(jsonPath("$.dateFrom").value("2026-10-13"))
                .andExpect(jsonPath("$.dateTo").value("2026-10-13"))
                .andExpect(jsonPath("$.createdBy").value("Test bm"))
                .andExpect(jsonPath("$.createdAt").value("2026-10-13T08:00:00"))
                .andExpect(jsonPath("$.seller.taxCode").value("0109999999"))
                .andExpect(jsonPath("$.seller.storeName").value("Gia Lâm"))
                .andExpect(jsonPath("$.orders[*].orderId", contains((int) first, (int) second)))
                .andExpect(jsonPath("$.orders[0].completedAt").value("2026-10-13T08:00:00"))
                .andExpect(jsonPath("$.orders[0].paymentMethod").value("TM"))
                .andExpect(jsonPath("$.orders[0].vatRate").doesNotExist())
                .andExpect(jsonPath("$.orders[0].lines[0].sku").value("MA-PHANH-01"))
                .andExpect(jsonPath("$.orders[0].lines[0].quantity").value(2))
                .andExpect(jsonPath("$.orders[0].lines[1].sku").value("NHOT-01"))
                .andExpect(jsonPath("$.orders[0].total").value(285_000))
                .andExpect(jsonPath("$.orders[0].buyerType").value("CONSUMER"))
                .andExpect(jsonPath("$.orders[0].switchedToCompanyAt").value(nullValue()))
                .andExpect(jsonPath("$.orders[0].exportCount").value(1))
                .andExpect(jsonPath("$.orders[0].lastExportedBy").value("Test bm"))
                .andExpect(jsonPath("$.orders[0].correctedAfterExport").value(false))
                .andExpect(jsonPath("$.orders[1].total").value(170_000))
                .andExpect(jsonPath("$.skipped[*].orderId", contains((int) company, (int) waiting, (int) returned)))
                .andExpect(jsonPath("$.skipped[*].reason", contains("ALREADY_EXPORTED", "OPEN_CORRECTION",
                        "NOTHING_LEFT")));
        long batch = jdbc.queryForObject("SELECT max(id) FROM einvoice_batch", Long.class);

        // Each order is marked and remembers its batch.
        detail(managerToken, first).andExpect(jsonPath("$.einvoice.exported").value(true))
                .andExpect(jsonPath("$.einvoice.buyerType").value("CONSUMER"))
                .andExpect(jsonPath("$.einvoice.batchId").value(batch))
                .andExpect(jsonPath("$.einvoice.exportCount").value(1))
                .andExpect(jsonPath("$.history[0].action").value("EINVOICE_BATCHED"));
        assertThat(jdbc.queryForList("SELECT entity_id || ':' || (new_data->>'einvoice_batch_id') FROM audit_log "
                + "WHERE action = 'SALES_ORDER_EINVOICE_BATCHED' ORDER BY entity_id", String.class))
                .containsExactly(first + ":" + batch, second + ":" + batch);
        mvc.perform(get("/api/v1/reports/einvoices?exported=false").header(HttpHeaders.AUTHORIZATION, managerToken))
                .andExpect(jsonPath("$.rows[*].orderId",
                        containsInAnyOrder((int) unticked, (int) waiting, (int) returned)));

        // Ticking them again takes nothing more, and keeps no empty batch.
        create(ownerToken, store, "2026-10-13", "2026-10-13", first, second).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG380"))
                .andExpect(jsonPath("$.message").value("Không có đơn nào trong các đơn đã chọn gom được vào file "
                        + "khách lẻ."));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM einvoice_batch", Integer.class)).isOne();

        // The order left unticked, and the one of the day before, in later batches.
        create(managerToken, store, "2026-10-13", "2026-10-13", unticked, first).andExpect(status().isCreated())
                .andExpect(jsonPath("$.orders[*].orderId", contains((int) unticked)))
                .andExpect(jsonPath("$.skipped[*].orderId", contains((int) first)))
                .andExpect(jsonPath("$.skipped[0].reason").value("ALREADY_EXPORTED"));
        create(managerToken, store, "2026-10-01", "2026-10-13", yesterday).andExpect(status().isCreated())
                .andExpect(jsonPath("$.dateFrom").value("2026-10-01"))
                .andExpect(jsonPath("$.orders[*].orderId", contains((int) yesterday)));
        create(ownerToken, otherStore, "2026-10-13", "2026-10-13", elsewhere).andExpect(status().isCreated())
                .andExpect(jsonPath("$.createdBy").value("Test owner"))
                .andExpect(jsonPath("$.seller.storeName").value("Long Biên"))
                .andExpect(jsonPath("$.orders[*].orderId", contains((int) elsewhere)));
    }

    @Test
    void aCorrectionSubmittedWhileTheBatchWaitsKeepsItsOrderOut() throws Exception {
        long racing = completedOrder(pad, 1);
        long other = completedOrder(oil, 1);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        MvcResult result;
        try (Connection submitting = jdbc.getDataSource().getConnection()) {
            // A correction of the order is being submitted: it holds the order, as DocumentCorrections.lockSource
            // does, and has saved its request without committing yet.
            submitting.setAutoCommit(false);
            try (PreparedStatement lock = submitting.prepareStatement(
                    "SELECT id FROM sales_order WHERE id = ? FOR UPDATE")) {
                lock.setLong(1, racing);
                lock.executeQuery().close();
            }
            try (PreparedStatement insert = submitting.prepareStatement("INSERT INTO adjustment_request "
                    + "(adjustment_type, store_id, sales_order_id, reason, status, requested_by, submitted_at) "
                    + "VALUES ('DOCUMENT_CORRECTION', ?, ?, 'Giao thiếu', 'PENDING', ?, '2026-10-13 08:00')")) {
                insert.setLong(1, store);
                insert.setLong(2, racing);
                insert.setLong(3, manager.getId());
                insert.executeUpdate();
            }
            Future<MvcResult> sent = executor.submit(() ->
                    create(managerToken, store, "2026-10-13", "2026-10-13", racing, other).andReturn());
            // The batch waits for the order; the correction commits meanwhile.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!sent.isDone() && System.nanoTime() < deadline && jdbc.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'", Long.class) == 0) {
                Thread.sleep(20);
            }
            submitting.commit();
            result = sent.get(30, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        String body = result.getResponse().getContentAsString();
        assertThat(result.getResponse().getStatus()).as(body).isEqualTo(201);
        assertThat(JsonPath.<List<Integer>>read(body, "$.orders[*].orderId")).containsExactly((int) other);
        assertThat(JsonPath.<List<Integer>>read(body, "$.skipped[*].orderId")).containsExactly((int) racing);
        assertThat(JsonPath.<List<String>>read(body, "$.skipped[*].reason")).containsExactly("OPEN_CORRECTION");
        assertThat(jdbc.queryForObject("SELECT einvoice_buyer_type FROM sales_order WHERE id = ?", String.class,
                racing)).isNull();
    }

    @Test
    void onlyTheStoresSellerMakesABatchOfAtMost31DaysFromTheStartDay() throws Exception {
        long sale = completedOrder(pad, 1);
        create(staffToken, store, "2026-10-13", "2026-10-13", sale).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        create(otherManagerToken, store, "2026-10-13", "2026-10-13", sale).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        Map<String, Object> noStore = new LinkedHashMap<>();
        noStore.put("from", "2026-10-13");
        noStore.put("to", "2026-10-13");
        noStore.put("orderIds", List.of(sale));
        send(ownerToken, noStore).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.storeId").value("Vui lòng chọn cửa hàng."));
        Map<String, Object> noOrder = new LinkedHashMap<>(noStore);
        noOrder.put("storeId", store);
        noOrder.put("orderIds", List.of());
        send(ownerToken, noOrder).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.orderIds").value("Vui lòng chọn ít nhất một đơn."));
        noOrder.remove("orderIds");
        send(ownerToken, noOrder).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.orderIds").value("Vui lòng chọn ít nhất một đơn."));
        noOrder.put("orderIds", Arrays.asList(sale, null));
        send(ownerToken, noOrder).andExpect(status().isBadRequest());
        create(managerToken, store, "2026-10-13", "2026-10-13", LongStream.rangeClosed(1, 1001)
                .toArray()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.orderIds").value("Mỗi đợt tối đa 1000 đơn."));
        // Only ids of no order, or of another store's order: nothing to take.
        long elsewhere = completedOrder(pad, 1);
        jdbc.update("UPDATE sales_order SET store_id = ? WHERE id = ?", otherStore, elsewhere);
        create(managerToken, store, "2026-10-13", "2026-10-13", 999_999, elsewhere).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG380"));
        create(ownerToken, 999, "2026-10-13", "2026-10-13", sale).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MSG52"));
        create(managerToken, store, "2026-09-12", "2026-10-13", sale).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG264"))
                .andExpect(jsonPath("$.message").value("Khoảng ngày không hợp lệ. Ngày bắt đầu không được sau ngày "
                        + "kết thúc và khoảng ngày tối đa 31 ngày."));
        create(managerToken, store, "2026-10-14", "2026-10-13", sale).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG264"));

        // Never before the start day of the e-invoice list.
        jdbc.update("UPDATE sales_order SET completed_at = '2025-12-31 10:00' WHERE id = ?", sale);
        create(managerToken, store, "2025-12-20", "2026-01-05", sale).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG380"));
        create(managerToken, store, "2025-12-01", "2025-12-31", sale).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG380"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM einvoice_batch", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT einvoice_buyer_type FROM sales_order WHERE id = ?", String.class,
                sale)).isNull();
    }

    @Test
    void aBatchReadAgainShowsItsOrdersAsTheyStandNow() throws Exception {
        long moved = completedOrder(pad, 1);
        long corrected = completedOrder(pad, 2);
        long batch = batch(managerToken, store, "2026-10-13", "2026-10-13", moved, corrected);
        read(staffToken, batch).andExpect(status().isForbidden());
        read(otherManagerToken, batch).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        read(managerToken, batch + 1).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MSG384"))
                .andExpect(jsonPath("$.message").value("Không tìm thấy đợt xuất HĐĐT khách lẻ."));

        clock.advance(Duration.ofHours(1));
        signInAll();
        exportEInvoice(managerToken, moved, buyer("0101234567")).andExpect(status().isOk())
                .andExpect(jsonPath("$.causes", contains("MOVED_FROM_BATCH")));
        applyCorrection(corrected, "2026-10-13 09:30", 1, -100_000);

        read(ownerToken, batch).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(batch))
                .andExpect(jsonPath("$.skipped", empty()))
                .andExpect(jsonPath("$.orders[*].orderId", contains((int) moved, (int) corrected)))
                .andExpect(jsonPath("$.orders[0].buyerType").value("COMPANY"))
                .andExpect(jsonPath("$.orders[0].switchedToCompanyAt").value("2026-10-13T09:00:00"))
                .andExpect(jsonPath("$.orders[0].exportCount").value(2))
                .andExpect(jsonPath("$.orders[1].buyerType").value("CONSUMER"))
                .andExpect(jsonPath("$.orders[1].switchedToCompanyAt").value(nullValue()))
                .andExpect(jsonPath("$.orders[1].correctedAfterExport").value(true))
                .andExpect(jsonPath("$.orders[1].lines[0].quantity").value(1))
                .andExpect(jsonPath("$.orders[1].total").value(100_000));
        read(managerToken, batch).andExpect(status().isOk());
    }

    @Test
    void anOrderExportedForAnIndividualStaysOutOfABatchAndOneThatLeftIsNoted() throws Exception {
        long named = completedOrder(pad, 1);
        exportIndividual(managerToken, named, individual("Nguyễn Văn An")).andExpect(status().isOk());
        long walkIn = completedOrder(pad, 1);
        create(managerToken, store, "2026-10-13", "2026-10-13", named, walkIn).andExpect(status().isCreated())
                .andExpect(jsonPath("$.orders[*].orderId", contains((int) walkIn)))
                .andExpect(jsonPath("$.skipped[*].orderId", contains((int) named)))
                .andExpect(jsonPath("$.skipped[0].reason").value("ALREADY_EXPORTED"));
        long batch = jdbc.queryForObject("SELECT max(id) FROM einvoice_batch", Long.class);

        clock.advance(Duration.ofHours(1));
        signInAll();
        exportIndividual(managerToken, walkIn, individual("Trần Thị Bình")).andExpect(status().isOk());
        read(managerToken, batch).andExpect(jsonPath("$.orders[0].orderId").value(walkIn))
                .andExpect(jsonPath("$.orders[0].buyerType").value("INDIVIDUAL"))
                .andExpect(jsonPath("$.orders[0].switchedToCompanyAt").value("2026-10-13T09:00:00"));
    }

    private ResultActions create(String token, long storeId, String from, String to, long... orders)
            throws Exception {
        return send(token, Map.of("storeId", storeId, "from", from, "to", to, "orderIds", orders));
    }

    private ResultActions send(String token, Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/v1/einvoice-batches").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content(json(body)));
    }

    private ResultActions read(String token, long batch) throws Exception {
        return mvc.perform(get("/api/v1/einvoice-batches/" + batch).header(HttpHeaders.AUTHORIZATION, token));
    }
}
