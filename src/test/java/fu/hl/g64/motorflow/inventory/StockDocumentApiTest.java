package fu.hl.g64.motorflow.inventory;

import com.jayway.jsonpath.JsonPath;
import fu.hl.g64.motorflow.transfer.TransferFlowTestData;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Stock documents (Q8) of a transfer and of a stock count: both directions of a transfer, an excess sent back from the
 * source, a count with two steps on one lot, and the paging of the list. The detail of every row is checked against
 * the list by {@link StockDocumentChecks}.
 */
class StockDocumentApiTest extends TransferFlowTestData {

    private static final String DOCUMENTS = "/api/v1/stock-documents";

    @Test
    void transferDocumentsAreOutAtTheSourceAndInAtTheDestination() throws Exception {
        long earlier = lot(source, brake, 3, 100_000, today.plusDays(30), "A");
        long matching = lot(source, brake, 5, 100_000, today.plusDays(60), "B");
        long order = dispatchedOrder(brake, 2);
        long receipt = arrive("bmlb", order);
        assign("bmlb", "INSPECTION", receipt, destStaff).andExpect(status().isOk());
        mvc.perform(put(ORDERS + "/" + order + "/receipts/" + receipt + "/result")
                        .header(HttpHeaders.AUTHORIZATION, signIn("nvlb")).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("inspectionNote", "Thua 2",
                                "lines", List.of(Map.of("productId", brake, "passedQty", 4, "damagedQty", 0,
                                        "expiryDate", today.plusDays(60).toString()))))))
                .andExpect(status().isOk());
        confirm("bmlb", order, receipt).andExpect(status().isOk());
        Long line = jdbc.queryForObject("SELECT id FROM goods_receipt_note_line WHERE goods_receipt_note_id = ?",
                Long.class, receipt);
        decide(order, receipt, json(Map.of("lines", List.of(Map.of("lineId", line, "decision", "ACCEPTED")))))
                .andExpect(status().isOk());
        action("owner", order, "/close").andExpect(status().isOk());

        // The dispatch: 2 out of the source, under the transfer order.
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("type", "TRANSFER_ORDER").param("direction", "OUT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].kind").value("TRANSFER_DISPATCH"))
                .andExpect(jsonPath("$.items[0].sourceId").value(order))
                .andExpect(jsonPath("$.items[0].storeId").value(source))
                .andExpect(jsonPath("$.items[0].quantity").value(2));
        // The receipt at the destination: IN, 4 in all with the accepted excess.
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("type", "GOODS_RECEIPT_NOTE").param("direction", "IN").param("storeId", String.valueOf(dest)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].kind").value("TRANSFER_RECEIPT"))
                .andExpect(jsonPath("$.items[0].sourceId").value(receipt))
                .andExpect(jsonPath("$.items[0].quantity").value(4));
        // The excess sent back from the source: a receipt document with an OUT direction at the source.
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("type", "GOODS_RECEIPT_NOTE").param("direction", "OUT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].kind").value("TRANSFER_EXCESS_DISPATCH"))
                .andExpect(jsonPath("$.items[0].sourceId").value(receipt))
                .andExpect(jsonPath("$.items[0].storeId").value(source))
                .andExpect(jsonPath("$.items[0].quantity").value(2));
        mvc.perform(get(DOCUMENTS + "/GOODS_RECEIPT_NOTE/" + receipt).header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("storeId", String.valueOf(source)).param("direction", "OUT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.lines.length()").value(1))
                .andExpect(jsonPath("$.lines[0].quantity").value(2))
                .andExpect(jsonPath("$.lines[0].lotId").value(matching))
                .andExpect(jsonPath("$.lines[0].value").value(200_000));
        assertThat(lotStock(earlier, source, "AVAILABLE")).isEqualTo(1);
        assertThat(lotStock(matching, source, "AVAILABLE")).isEqualTo(3);
        // Two lots received at the source, the dispatch, the receipt at the destination and the excess sent back.
        assertThat(StockDocumentChecks.assertDetailsMatchTheList(mvc, jsonMapper, signIn("owner")))
                .isEqualTo(5);
    }

    @Test
    void aCountWithTwoStepsOnOneLotIsOneLineWithTheSumOfTheSteps() throws Exception {
        long chainLot = lot(source, chain, 10, 100_000, null, "C");
        long period = jdbc.queryForObject("SELECT id FROM inventory_period WHERE status = 'OPEN'", Long.class);
        long count = jdbc.queryForObject("""
                INSERT INTO stock_count (store_id, inventory_period_id, count_type, count_date, scope_type, created_by)
                VALUES (?, ?, 'CYCLE', ?, 'WHOLE', ?) RETURNING id
                """, Long.class, source, period, today, owner.getId());
        countMovement(count, period, chain, chainLot, -2);
        countMovement(count, period, chain, chainLot, -1);

        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("type", "STOCK_COUNT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].kind").value("STOCK_COUNT"))
                .andExpect(jsonPath("$.items[0].direction").value("OUT"))
                .andExpect(jsonPath("$.items[0].code").value("KK-%04d".formatted(count)))
                .andExpect(jsonPath("$.items[0].lineCount").value(1))
                .andExpect(jsonPath("$.items[0].quantity").value(3));
        mvc.perform(get(DOCUMENTS + "/STOCK_COUNT/" + count).header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("storeId", String.valueOf(source)).param("direction", "OUT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.lines.length()").value(1))
                .andExpect(jsonPath("$.lines[0].lotId").value(chainLot))
                .andExpect(jsonPath("$.lines[0].quantity").value(3))
                .andExpect(jsonPath("$.lines[0].value").value(300_000));
        assertThat(StockDocumentChecks.assertDetailsMatchTheList(mvc, jsonMapper, signIn("owner")))
                .isEqualTo(2);
    }

    @Test
    void pagingCountsEveryMatchingDocumentNotOnlyThePage() throws Exception {
        lot(source, brake, 10, 50_000, null, "P-A");
        lot(source, chain, 10, 50_000, null, "P-B");
        lot(dest, brake, 10, 50_000, null, "P-C");
        dispatchedOrder(brake, 2);
        String owner = signIn("owner");

        // Three IN documents (one per lot, one of them at the destination) and one OUT (the dispatch) in all.
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, owner).param("direction", "IN")
                        .param("size", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(3))
                .andExpect(jsonPath("$.items.length()").value(2));
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, owner).param("direction", "IN")
                        .param("page", "1").param("size", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(3))
                .andExpect(jsonPath("$.items.length()").value(1));
        // Past the last page: no rows, but the total is still the full count.
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, owner).param("direction", "IN")
                        .param("page", "5").param("size", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(3))
                .andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, owner).param("page", "9").param("size", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(4))
                .andExpect(jsonPath("$.items.length()").value(0));
        // A warehouse with no stock documents: page 0 is empty and the total is 0.
        long empty = createStore("Kho trống");
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, owner).param("storeId", String.valueOf(empty)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(0))
                .andExpect(jsonPath("$.items.length()").value(0));
        assertThat(StockDocumentChecks.assertDetailsMatchTheList(mvc, jsonMapper, owner)).isEqualTo(4);
    }

    @Test
    void aWrongItemLeavesTheSourceAndArrivesAtTheDestination() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long chainLot = lot(source, chain, 3, 200_000, null, "X1");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 3, 2, 0)).andExpect(status().isOk());
        record("bmlb", order, chain, 2, null).andExpect(status().isOk());
        long event = eventIdOf(pending());
        confirmWrongItem("bmcg", order, event).andExpect(status().isOk());

        // Only the two legs of the swap: the source's out and the destination's in, no IN_TRANSIT document.
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("type", "DISCREPANCY_RESOLUTION_EVENT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(2));
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("kind", "TRANSFER_WRONG_ITEM").param("direction", "OUT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].kind").value("TRANSFER_WRONG_ITEM"))
                .andExpect(jsonPath("$.items[0].code").value("DC-%04d".formatted(order)))
                .andExpect(jsonPath("$.items[0].sourceType").value("DISCREPANCY_RESOLUTION_EVENT"))
                .andExpect(jsonPath("$.items[0].sourceId").value(event))
                .andExpect(jsonPath("$.items[0].storeId").value(source))
                .andExpect(jsonPath("$.items[0].transferOrderId").value(order))
                .andExpect(jsonPath("$.items[0].lineCount").value(1))
                .andExpect(jsonPath("$.items[0].quantity").value(2));
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("kind", "TRANSFER_WRONG_ITEM").param("direction", "IN"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].kind").value("TRANSFER_WRONG_ITEM"))
                .andExpect(jsonPath("$.items[0].storeId").value(dest))
                .andExpect(jsonPath("$.items[0].code").value("DC-%04d".formatted(order)))
                .andExpect(jsonPath("$.items[0].transferOrderId").value(order))
                .andExpect(jsonPath("$.items[0].lineCount").value(1))
                .andExpect(jsonPath("$.items[0].quantity").value(2));
        mvc.perform(get(DOCUMENTS + "/DISCREPANCY_RESOLUTION_EVENT/" + event)
                        .header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("storeId", String.valueOf(source)).param("direction", "OUT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.lines.length()").value(1))
                .andExpect(jsonPath("$.lines[0].lotId").value(chainLot))
                .andExpect(jsonPath("$.lines[0].quantity").value(2));
        StockDocumentChecks.assertDetailsMatchTheList(mvc, jsonMapper, signIn("owner"));
    }

    @Test
    void aShortReturnedGoesBackIntoTheSourceAsAnInDocument() throws Exception {
        lot(source, brake, 3, 100_000, today.plusDays(30), "SOON");
        long later = lot(source, brake, 5, 100_000, today.plusDays(60), "LATER");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 3, 0, 0)).andExpect(status().isOk());
        noReplacement("bmlb", order, 2).andExpect(status().isOk());
        action("owner", order, "/close").andExpect(status().isOk());

        // The IN_TRANSIT leg at the destination is left out: the only document of the event is the return.
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("type", "DISCREPANCY_RESOLUTION_EVENT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].kind").value("TRANSFER_SHORT_RETURNED"))
                .andExpect(jsonPath("$.items[0].direction").value("IN"))
                .andExpect(jsonPath("$.items[0].storeId").value(source))
                .andExpect(jsonPath("$.items[0].code").value("DC-%04d".formatted(order)))
                .andExpect(jsonPath("$.items[0].transferOrderId").value(order))
                .andExpect(jsonPath("$.items[0].quantity").value(2));
        long event = jdbc.queryForObject("SELECT DISTINCT discrepancy_resolution_event_id FROM stock_movement "
                + "WHERE movement_type = 'TRANSFER_SHORT_RETURNED'", Long.class);
        mvc.perform(get(DOCUMENTS + "/DISCREPANCY_RESOLUTION_EVENT/" + event)
                        .header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("storeId", String.valueOf(source)).param("direction", "IN"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.lines.length()").value(1))
                .andExpect(jsonPath("$.lines[0].lotId").value(later))
                .andExpect(jsonPath("$.lines[0].quantity").value(2));
        StockDocumentChecks.assertDetailsMatchTheList(mvc, jsonMapper, signIn("owner"));
    }

    @Test
    void aReceiptCorrectedIsAnInDocumentAtTheDestination() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        lot(source, chain, 5, 200_000, null, "X1");
        long order = dispatchedOrder(brake, 5);
        long receipt = received(order, 3, 1, 1);
        confirm("bmlb", order, receipt).andExpect(status().isOk());
        record("bmlb", order, chain, 1, null).andExpect(status().isOk());
        long caseId = jdbc.queryForObject("SELECT id FROM discrepancy_case WHERE transfer_order_id = ?", Long.class,
                order);
        miscount("owner", order, caseId, "Đếm nhầm").andExpect(status().isOk());

        // The IN_TRANSIT leg at the destination is left out: the only document of the event is the correction.
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("type", "DISCREPANCY_RESOLUTION_EVENT"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].kind").value("TRANSFER_RECEIPT_CORRECTED"))
                .andExpect(jsonPath("$.items[0].direction").value("IN"))
                .andExpect(jsonPath("$.items[0].storeId").value(dest))
                .andExpect(jsonPath("$.items[0].code").value("DC-%04d".formatted(order)))
                .andExpect(jsonPath("$.items[0].transferOrderId").value(order))
                .andExpect(jsonPath("$.items[0].discrepancyCaseId").value(caseId))
                .andExpect(jsonPath("$.items[0].lineCount").value(1))
                .andExpect(jsonPath("$.items[0].quantity").value(2));
        long event = jdbc.queryForObject("SELECT DISTINCT discrepancy_resolution_event_id FROM stock_movement "
                + "WHERE movement_type = 'TRANSFER_RECEIPT_CORRECTED'", Long.class);
        mvc.perform(get(DOCUMENTS + "/DISCREPANCY_RESOLUTION_EVENT/" + event)
                        .header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("storeId", String.valueOf(dest)).param("direction", "IN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.document.kind").value("TRANSFER_RECEIPT_CORRECTED"))
                .andExpect(jsonPath("$.document.code").value("DC-%04d".formatted(order)))
                .andExpect(jsonPath("$.lines.length()").value(1))
                .andExpect(jsonPath("$.lines[0].quantity").value(2));
        // The search takes the code in lower case; the dispatch under the same transfer order is found too.
        mvc.perform(get(DOCUMENTS).header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .param("q", "DC-%04d".formatted(order).toLowerCase()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.kind == 'TRANSFER_RECEIPT_CORRECTED')].storeId", contains((int) dest)));
        StockDocumentChecks.assertDetailsMatchTheList(mvc, jsonMapper, signIn("owner"));
    }

    private void countMovement(long count, long period, long product, long lot, int amount) {
        jdbc.update("""
                INSERT INTO stock_movement (store_id, product_id, lot_id, inventory_period_id, stock_status,
                    quantity_change, unit_cost, value, movement_type, stock_count_id, performed_by, occurred_at)
                VALUES (?, ?, ?, ?, 'AVAILABLE', ?, 100000, ?, 'COUNT_ADJUSTMENT', ?, ?, now())
                """, source, product, lot, period, amount, 100_000L * amount, count, owner.getId());
    }

    private ResultActions action(String username, long order, String action) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + action).header(HttpHeaders.AUTHORIZATION, signIn(username)));
    }

    private ResultActions decide(long order, long receipt, String body) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/receipts/" + receipt + "/excess-decision")
                .header(HttpHeaders.AUTHORIZATION, signIn("owner")).contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    /** Arrives and is inspected: {@code passed} good, {@code damaged} damaged, {@code wrong} wrong items of brake. */
    private long received(long order, int passed, int wrong, int damaged) throws Exception {
        long receipt = arrive("bmlb", order);
        assign("bmlb", "INSPECTION", receipt, destStaff).andExpect(status().isOk());
        mvc.perform(put(ORDERS + "/" + order + "/receipts/" + receipt + "/result")
                        .header(HttpHeaders.AUTHORIZATION, signIn("nvlb")).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("inspectionNote", "Kiểm nhận có sai lệch.", "lines", List.of(Map.of(
                                "productId", brake, "passedQty", passed, "wrongItemQty", wrong,
                                "damagedQty", damaged))))))
                .andExpect(status().isOk());
        return receipt;
    }

    private ResultActions record(String username, long order, long received, int quantity, LocalDate expiry)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("productId", brake);
        body.put("receivedProductId", received);
        body.put("quantity", quantity);
        if (expiry != null) {
            body.put("expiryDate", expiry.toString());
        }
        return mvc.perform(post(ORDERS + "/" + order + "/wrong-items").header(HttpHeaders.AUTHORIZATION,
                signIn(username)).contentType(MediaType.APPLICATION_JSON).content(json(body)));
    }

    private ResultActions pending() throws Exception {
        return mvc.perform(get(ORDERS + "/wrong-items/pending").header(HttpHeaders.AUTHORIZATION, signIn("bmcg")));
    }

    private ResultActions confirmWrongItem(String username, long order, long eventId) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/wrong-items/" + eventId + "/confirm")
                .header(HttpHeaders.AUTHORIZATION, signIn(username)));
    }

    private ResultActions noReplacement(String username, long order, int quantity) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/discrepancy/decisions")
                .header(HttpHeaders.AUTHORIZATION, signIn(username)).contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("productId", brake, "decision", "NO_REPLACEMENT", "quantity", quantity))));
    }

    private ResultActions miscount(String username, long order, long caseId, String reason) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/discrepancies/" + caseId + "/receiver-miscount")
                .header(HttpHeaders.AUTHORIZATION, signIn(username)).contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("reason", reason))));
    }

    private static long eventIdOf(ResultActions pending) throws Exception {
        String body = pending.andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$[0].eventId")).longValue();
    }
}
