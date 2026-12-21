package fu.hl.g64.motorflow.transfer;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** BR-60, BR-68: the figures of a transfer match what was posted out of transit, whatever the order of receipts. */
class TransferConsistencyApiTest extends TransferFlowTestData {

    @Test
    void lateReceiptAgainstAnOpenReturnCountsAtMostWhatItExpects() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 4);
        int afterDispatch = stock(source, brake, "available_qty");
        assertInvariant(order, 4);

        confirm("bmlb", order, inspected(order, brake, 1, 0)).andExpect(status().isOk());
        assertInvariant(order, 3);

        long back = arriveReturn(order, 2);
        assertInvariant(order, 3);
        chooseLate(order, brake, 1).andExpect(status().isOk());
        long late = arrive("bmlb", order);
        assertThat(jdbc.queryForObject("SELECT document_qty FROM goods_receipt_note_line WHERE goods_receipt_note_id = ?",
                Integer.class, late)).isEqualTo(1);
        assign("bmlb", "INSPECTION", late, destStaff).andExpect(status().isOk());
        result("nvlb", order, late, brake, 3, 0).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG224"));
        result("nvlb", order, late, brake, 1, 0).andExpect(status().isOk());
        confirm("bmlb", order, late).andExpect(status().isOk());
        assertInvariant(order, 2);

        assign("bmcg", "INSPECTION", back, sourceStaff).andExpect(status().isOk());
        result("nvcg", order, back, brake, 0, 0).andExpect(status().isOk());
        confirm("bmcg", order, back).andExpect(status().isOk());
        assertInvariant(order, 2);

        // R-06: the return decision stays pending after a return recorded as 0, so it still claims the 2 units.
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG210"));
        // PM 23/11: no new decision may replace it; the source opens the return again and it comes back.
        long again = openReturn(order, 2);
        assign("bmcg", "INSPECTION", again, sourceStaff).andExpect(status().isOk());
        result("nvcg", order, again, brake, 2, 0).andExpect(status().isOk());
        confirm("bmcg", order, again).andExpect(status().isOk());
        assertInvariant(order, 0);

        mvc.perform(post(ORDERS + "/" + order + "/close").header(HttpHeaders.AUTHORIZATION, signIn("owner")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(2);
        assertThat(stock(dest, brake, "in_transit_qty")).isZero();
        assertThat(stock(source, brake, "available_qty")).isEqualTo(afterDispatch + 2);
    }

    @Test
    void aReturnDecisionNotYetOpenedByTheSourceAlsoCapsALateReceipt() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 4);
        int afterDispatch = stock(source, brake, "available_qty");
        confirm("bmlb", order, inspected(order, brake, 1, 0)).andExpect(status().isOk());

        legacyDecision(order, brake, "RECEIVED_BACK_AT_SOURCE", 2, null);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM goods_receipt_note WHERE receipt_type = "
                + "'RETURN_TO_SOURCE'", Long.class)).isZero();
        chooseLate(order, brake, 1).andExpect(status().isOk());
        long late = arrive("bmlb", order);
        assertThat(jdbc.queryForObject("SELECT document_qty FROM goods_receipt_note_line WHERE goods_receipt_note_id = ?",
                Integer.class, late)).isEqualTo(1);
        assign("bmlb", "INSPECTION", late, destStaff).andExpect(status().isOk());
        result("nvlb", order, late, brake, 3, 0).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG224"));
        result("nvlb", order, late, brake, 1, 0).andExpect(status().isOk());
        confirm("bmlb", order, late).andExpect(status().isOk());

        // PM 23/11: the decision from before is still carried out by the source.
        long back = openReturn(order, 2);
        assign("bmcg", "INSPECTION", back, sourceStaff).andExpect(status().isOk());
        result("nvcg", order, back, brake, 2, 0).andExpect(status().isOk());
        confirm("bmcg", order, back).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM discrepancy_resolution_event WHERE resolution_type = "
                + "'RECEIVED_BACK_AT_SOURCE' AND confirmed_at IS NULL", Long.class)).isZero();
        close(order).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));

        assertThat(stock(dest, brake, "available_qty")).isEqualTo(2);
        assertThat(stock(dest, brake, "in_transit_qty")).isZero();
        assertThat(stock(source, brake, "available_qty")).isEqualTo(afterDispatch + 2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM goods_receipt_note_line l JOIN goods_receipt_note g ON "
                + "g.id = l.goods_receipt_note_id WHERE g.transfer_order_id = ? AND l.excess_qty > 0", Long.class,
                order)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM discrepancy_resolution_event e JOIN discrepancy_case c ON "
                + "c.id = e.discrepancy_case_id WHERE c.transfer_order_id = ? AND e.resolution_type = 'APPROVED_LOSS'",
                Long.class, order)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM adjustment_request WHERE transfer_order_id = ?",
                Long.class, order)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_movement WHERE transfer_order_id = ? AND "
                + "movement_type IN ('ADJUSTMENT', 'EXCESS_ACCEPTED', 'EXCESS_REJECTED', 'RETURN_HOLD')", Long.class,
                order)).isZero();
    }

    @Test
    void aPendingLossAlsoCapsALateReceipt() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 4);
        confirm("bmlb", order, inspected(order, brake, 1, 0)).andExpect(status().isOk());
        long adjustment = jdbc.queryForObject("INSERT INTO adjustment_request (adjustment_type, store_id, "
                + "transfer_order_id, reason, status, requested_by) VALUES ('STOCK_LOSS', ?, ?, 'Mất khi vận chuyển', "
                + "'PENDING', ?) RETURNING id", Long.class, dest, order, destManager.getId());
        jdbc.update("INSERT INTO adjustment_stock_line (adjustment_request_id, store_id, product_id, stock_status, "
                + "quantity_change) VALUES (?, ?, ?, 'IN_TRANSIT', -1)", adjustment, dest, brake);
        legacyDecision(order, brake, "APPROVED_LOSS", 1, adjustment);
        chooseLate(order, brake, 2).andExpect(status().isOk());
        long late = arrive("bmlb", order);
        assign("bmlb", "INSPECTION", late, destStaff).andExpect(status().isOk());

        result("nvlb", order, late, brake, 3, 0).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG224"));
        result("nvlb", order, late, brake, 2, 0).andExpect(status().isOk());
    }

    @Test
    void genuineExcessIsStillReportedAndConfirmedByTheSource() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 2);
        confirm("bmlb", order, inspected(order, brake, 3, 0)).andExpect(status().isOk());

        view("owner", "/" + order).andExpect(jsonPath("$.lines[0].receivedQty").value(2))
                .andExpect(jsonPath("$.lines[0].extraReceivedQty").value(1))
                .andExpect(jsonPath("$.lines[0].unresolvedQty").value(0));
        assertInvariant(order, 0);
        jdbc.update("UPDATE goods_receipt_note_line SET excess_decision = 'NOT_APPLICABLE' "
                + "WHERE excess_qty > 0 AND goods_receipt_note_id IN "
                + "(SELECT id FROM goods_receipt_note WHERE transfer_order_id = ?)", order);
        close(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG222"));
        mvc.perform(post(ORDERS + "/" + order + "/extra-dispatch").header(HttpHeaders.AUTHORIZATION, signIn("bmcg"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("lines", List.of(Map.of("productId", brake, "extraQty", 1))))))
                .andExpect(status().isOk());
        close(order).andExpect(status().isOk());

        assertThat(stock(dest, brake, "available_qty")).isEqualTo(3);
        assertThat(stock(source, brake, "available_qty")).isEqualTo(7);
    }

    @Test
    void anOpenReceiptBlocksClosing() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 4);
        confirm("bmlb", order, inspected(order, brake, 1, 0)).andExpect(status().isOk());
        arriveReturn(order, 3);

        mvc.perform(get(ORDERS + "/" + order + "/closing-preview").header(HttpHeaders.AUTHORIZATION, signIn("owner")))
                .andExpect(jsonPath("$.canClose").value(false))
                .andExpect(jsonPath("$.blockedBy", contains("MSG336", "MSG225")));
        close(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG336"));
    }

    @Test
    void anOpenReceiptBlocksClosingEvenWhenEveryPartHasItsResult() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 2);
        confirm("bmlb", order, inspected(order, brake, 2, 0)).andExpect(status().isOk());
        long open = jdbc.queryForObject("INSERT INTO goods_receipt_note (receipt_type, transfer_order_id, arrived_at) "
                + "VALUES ('TRANSFER_IN', ?, now()) RETURNING id", Long.class, order);
        jdbc.update("INSERT INTO goods_receipt_note_line (goods_receipt_note_id, product_id, document_qty, "
                + "delivered_qty, passed_qty) VALUES (?, ?, 1, 0, 0)", open, brake);

        mvc.perform(get(ORDERS + "/" + order + "/closing-preview").header(HttpHeaders.AUTHORIZATION, signIn("owner")))
                .andExpect(jsonPath("$.blockedBy", contains("MSG225")));
        close(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG225"));
    }

    @Test
    void nothingIsRecordedOrConfirmedOnAClosedOrder() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 4);
        confirm("bmlb", order, inspected(order, brake, 1, 0)).andExpect(status().isOk());
        long back = arriveReturn(order, 2);
        assign("bmcg", "INSPECTION", back, sourceStaff).andExpect(status().isOk());
        chooseLate(order, brake, 1).andExpect(status().isOk());
        long late = arrive("bmlb", order);
        assign("bmlb", "INSPECTION", late, destStaff).andExpect(status().isOk());
        result("nvlb", order, late, brake, 1, 0).andExpect(status().isOk());
        jdbc.update("UPDATE transfer_order SET status = 'CLOSED', closed_by = ?, closed_at = now() WHERE id = ?",
                owner.getId(), order);

        result("nvcg", order, back, brake, 0, 0).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG29"));
        mvc.perform(post(ORDERS + "/" + order + "/receipts/" + late + "/recount")
                        .header(HttpHeaders.AUTHORIZATION, signIn("bmlb")).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("reason", "Đếm lại"))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG29"));
        confirm("bmlb", order, late).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG29"));
        assertThat(stock(dest, brake, "in_transit_qty")).isEqualTo(3);
    }

    /**
     * UC-76 Step 3_Return to source of {@code quantity} brakes by the source Branch Manager, for a return decided
     * before PM 23/11 (R-06); the receipt's id.
     */
    private long arriveReturn(long order, int quantity) throws Exception {
        legacyDecision(order, brake, "RECEIVED_BACK_AT_SOURCE", quantity, null);
        return openReturn(order, quantity);
    }

    private long openReturn(long order, int quantity) throws Exception {
        mvc.perform(post(ORDERS + "/" + order + "/returns").header(HttpHeaders.AUTHORIZATION, signIn("bmcg"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("lines", List.of(Map.of("productId", brake, "quantity", quantity))))))
                .andExpect(status().isCreated());
        return jdbc.queryForObject("SELECT max(id) FROM goods_receipt_note", Long.class);
    }

    private ResultActions close(long order) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/close").header(HttpHeaders.AUTHORIZATION, signIn("owner")));
    }

    /** Destination IN_TRANSIT of the brakes = dispatched - received - returned - applied loss, as the order shows them. */
    private void assertInvariant(long order, int inTransit) throws Exception {
        String body = view("owner", "/" + order).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        int expected = (int) JsonPath.read(body, "$.lines[0].dispatchedQty")
                - (int) JsonPath.read(body, "$.lines[0].receivedQty")
                - (int) JsonPath.read(body, "$.lines[0].returnedQty")
                - (int) JsonPath.read(body, "$.lines[0].lossQty");
        assertThat(stock(dest, brake, "in_transit_qty")).isEqualTo(expected).isEqualTo(inTransit);
    }
}
