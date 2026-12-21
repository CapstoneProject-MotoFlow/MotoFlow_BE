package fu.hl.g64.motorflow.transfer;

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
 * PM 23/11 (plan "sai lệch điều chuyển" bản 2): shortage, excess, wrong items, losses and a receiver's miscount of a
 * transfer. X is the brake ordered, Y the chain sent by mistake; the source is Cầu Giấy, the destination Long Biên.
 */
class TransferDiscrepancyRulesApiTest extends TransferFlowTestData {

    @Test
    void wrongDeliveryRequiresSourceRedispatchAndMovesTheOriginalLotOnlyOnce() throws Exception {
        long lotId = lot(source, brake, 2, 100_000, null, "NX");
        long order = dispatchedOrder(brake, 2);
        confirm("bmlb", order, received(order, 0, 2, 0)).andExpect(status().isOk());
        long caseId = caseFor(order, brake);
        view("bmlb", "/" + order).andExpect(jsonPath("$.lines[0].awaitingRedispatchQty").value(2))
                .andExpect(jsonPath("$.lines[0].receivableQty").value(0))
                .andExpect(jsonPath("$.discrepancies[0].makeupOpenQty").value(0));
        assign("bmlb", "TRANSFER_RECEIVING", order, destStaff).andExpect(status().isConflict());
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG394"));
        decide("bmlb", order, "LATE_DELIVERY", 2).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].receivableQty").value(0));
        handBack("bmlb", order, 2).andExpect(status().isOk());
        confirmWrongItem("bmcg", order, eventIdOf(pending())).andExpect(status().isOk());
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG394"));
        redispatch("bmlb", order, caseId, 2, 0).andExpect(status().isForbidden());
        redispatch("owner", order, caseId, 2, 0).andExpect(status().isForbidden());
        redispatch("nvcg", order, caseId, 2, 0).andExpect(status().isForbidden());
        redispatch("bmcg", order, caseId, 3, 0).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG393"));
        redispatch("bmcg", order, caseId, 1, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].receivableQty").value(1))
                .andExpect(jsonPath("$.lines[0].awaitingRedispatchQty").value(1))
                .andExpect(jsonPath("$.lines[0].latePendingQty").value(2));
        redispatch("bmcg", order, caseId, 1, 0).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG391"));
        assertThat(lotStock(lotId, source, "AVAILABLE")).isZero();
        assertThat(lotStock(lotId, dest, "IN_TRANSIT")).isEqualTo(2);
        assertThat(stock(dest, brake, "available_qty")).isZero();
        assign("bmlb", "TRANSFER_RECEIVING", order, destStaff).andExpect(status().isOk());
        view("nvlb", "/" + order).andExpect(jsonPath("$.lines[0].receivableQty").value(1))
                .andExpect(jsonPath("$.lines[0].awaitingRedispatchQty").isEmpty());
        arriveAs("nvlb", order, arrivalNote()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.lines[0].documentQty").value(1));
        long late = jdbc.queryForObject("SELECT max(id) FROM goods_receipt_note", Long.class);
        result("nvlb", order, late, brake, 2, 0).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG392"));
        result("nvlb", order, late, brake, 1, 0).andExpect(status().isOk());
        confirm("bmlb", order, late).andExpect(status().isOk());
        confirm("bmlb", order, late).andExpect(status().isOk());
        assertThat(lotStock(lotId, dest, "IN_TRANSIT")).isEqualTo(1);
        assertThat(lotStock(lotId, dest, "AVAILABLE")).isEqualTo(1);
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG394"));

        redispatch("bmcg", order, caseId, 1, 1).andExpect(status().isOk());
        confirm("bmlb", order, inspected(order, brake, 1, 0)).andExpect(status().isOk());
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG210"));
        action("bmlb", order, "/discrepancy-acknowledgement").andExpect(status().isOk());
        action("bmcg", order, "/reconciliation-confirmation").andExpect(status().isOk());
        close(order).andExpect(status().isOk());
        assertThat(lotStock(lotId, dest, "AVAILABLE")).isEqualTo(2);
        assertThat(stock(dest, brake, "in_transit_qty")).isZero();
        assertThat(stock(source, brake, "available_qty")).isZero();
        assertThat(jdbc.queryForObject("SELECT sum(quantity_change) FROM stock_movement WHERE store_id = ? "
                + "AND lot_id = ? AND quantity_change < 0", Integer.class, source, lotId)).isEqualTo(-2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM discrepancy_resolution_event WHERE discrepancy_case_id = ? "
                + "AND resolution_type = 'WRONG_ITEM_REDISPATCHED'", Integer.class, caseId)).isEqualTo(2);
    }

    @Test
    void ordinaryShortageNeedsALateDecisionAndSubstitutionNeedsSourceConfirmation() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 4);
        confirm("bmlb", order, received(order, 1, 2, 0)).andExpect(status().isOk());
        long caseId = caseFor(order, brake);
        view("bmcg", "/" + order).andExpect(jsonPath("$.lines[0].receivableQty").value(0))
                .andExpect(jsonPath("$.lines[0].awaitingLateDecisionQty").value(1))
                .andExpect(jsonPath("$.lines[0].awaitingRedispatchQty").value(2))
                .andExpect(jsonPath("$.discrepancies[0].makeupOpenQty").value(1));
        mvc.perform(post(ORDERS).header(HttpHeaders.AUTHORIZATION, signIn("bmkt"))
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of(
                                "sourceStoreId", source, "destStoreId", dest, "lines", List.of(Map.of(
                                        "productId", brake, "plannedQty", 2, "makeupForCaseId", caseId))))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG206"));
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG395"));
        chooseLate(order, brake, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].receivableQty").value(1))
                .andExpect(jsonPath("$.lines[0].awaitingRedispatchQty").value(2));
        confirm("bmlb", order, inspected(order, brake, 1, 0)).andExpect(status().isOk());
        arrive(order).andExpect(status().isConflict());
        decide("bmlb", order, "NO_REPLACEMENT", 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].awaitingRedispatchQty").value(1));
        redispatch("bmcg", order, caseId, 1, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].latePendingQty").value(1));
        decide("bmlb", order, "NO_REPLACEMENT", 1).andExpect(status().isBadRequest());
        confirm("bmlb", order, received(order, 0, 1, 0)).andExpect(status().isOk());
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG394"));
        redispatch("bmcg", order, caseId, 1, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].latePendingQty").value(1));
        confirm("bmlb", order, inspected(order, brake, 1, 0)).andExpect(status().isOk());
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(3);
        assertThat(stock(source, brake, "available_qty")).isEqualTo(6);
    }

    @Test
    void lateDecisionAndRedispatchForTheSameSkuAreIndependentEvenAfterAnotherWrongDelivery() throws Exception {
        long lotId = lot(source, brake, 4, 100_000, null, "A");
        long order = dispatchedOrder(brake, 4);
        confirm("bmlb", order, received(order, 1, 1, 0)).andExpect(status().isOk());
        long caseId = caseFor(order, brake);
        redispatch("bmcg", order, caseId, 1, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].receivableQty").value(1))
                .andExpect(jsonPath("$.lines[0].awaitingLateDecisionQty").value(2));
        confirm("bmlb", order, received(order, 0, 1, 0)).andExpect(status().isOk());
        view("bmlb", "/" + order).andExpect(jsonPath("$.lines[0].receivableQty").value(0))
                .andExpect(jsonPath("$.lines[0].awaitingLateDecisionQty").value(2))
                .andExpect(jsonPath("$.lines[0].awaitingRedispatchQty").value(1));
        chooseLate(order, brake, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].receivableQty").value(1));
        redispatch("bmcg", order, caseId, 1, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].receivableQty").value(2))
                .andExpect(jsonPath("$.lines[0].latePendingQty").value(2));
        confirm("bmlb", order, inspected(order, brake, 2, 0)).andExpect(status().isOk());
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG395"));
        assertThat(lotStock(lotId, dest, "AVAILABLE")).isEqualTo(3);
        assertThat(lotStock(lotId, dest, "IN_TRANSIT")).isEqualTo(1);
        assertThat(lotStock(lotId, source, "AVAILABLE")).isZero();
    }

    @Test
    void ordinaryLateDecisionAndRedispatchForOneSkuAddUp() throws Exception {
        lot(source, brake, 4, 100_000, null, "A");
        long order = dispatchedOrder(brake, 4);
        confirm("bmlb", order, received(order, 2, 1, 0)).andExpect(status().isOk());
        chooseLate(order, brake, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].receivableQty").value(1));
        redispatch("bmcg", order, caseFor(order, brake), 1, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].receivableQty").value(2))
                .andExpect(jsonPath("$.lines[0].latePendingQty").value(2));
        confirm("bmlb", order, inspected(order, brake, 2, 0)).andExpect(status().isOk());
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(4);
        assertThat(stock(source, brake, "available_qty")).isZero();
    }

    @Test
    void onlyTheSubstitutedSkuCanReopenOnAMixedReceipt() throws Exception {
        long category = jdbc.queryForObject("SELECT category_id FROM product WHERE id = ?", Long.class, brake);
        long tire = product("LOP-MICH-90", "Lốp Michelin", category);
        lot(source, brake, 2, 100_000, null, "A");
        lot(source, chain, 5, 200_000, null, "B");
        lot(source, tire, 6, 300_000, null, "C");
        long order = dispatchedOrder(brake, 2, chain, 5, tire, 6);
        long receipt = arrive("bmlb", order);
        assign("bmlb", "INSPECTION", receipt, destStaff).andExpect(status().isOk());
        mvc.perform(put(ORDERS + "/" + order + "/receipts/" + receipt + "/result")
                        .header(HttpHeaders.AUTHORIZATION, signIn("nvlb")).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("inspectionNote", "Giao sai 2, hỏng 3.", "lines", List.of(
                                Map.of("productId", brake, "passedQty", 0, "wrongItemQty", 2, "damagedQty", 0),
                                Map.of("productId", chain, "passedQty", 5, "damagedQty", 0),
                                Map.of("productId", tire, "passedQty", 3, "damagedQty", 3))))))
                .andExpect(status().isOk());
        confirm("bmlb", order, receipt).andExpect(status().isOk());
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG394"));
        redispatch("bmcg", order, caseFor(order, tire), 1, 0).andExpect(status().isConflict());
        redispatch("bmcg", order, caseFor(order, brake), 2, 0).andExpect(status().isOk());
        long next = inspected(order, brake, 2, 0);
        confirm("bmlb", order, next).andExpect(status().isOk());
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(2);
        assertThat(stock(dest, chain, "available_qty")).isEqualTo(5);
        assertThat(stock(dest, tire, "available_qty")).isEqualTo(3);
        assertThat(stock(source, brake, "available_qty")).isZero();
    }

    @Test
    void anOldReceiptCannotPostUntilTheSourceConfirmsEnoughCorrectUnits() throws Exception {
        long lotId = lot(source, brake, 2, 100_000, null, "A");
        long order = dispatchedOrder(brake, 2);
        confirm("bmlb", order, received(order, 0, 2, 0)).andExpect(status().isOk());
        long caseId = caseFor(order, brake);
        // Simulate a receipt already submitted before V43 put the missing units on hold.
        setAwaitingRedispatch(order, 0);
        chooseLate(order, brake, 2).andExpect(status().isOk());
        long stale = inspected(order, brake, 2, 0);
        jdbc.update("UPDATE transfer_order_line SET awaiting_redispatch_qty = 2, late_awaiting_redispatch_qty = 2 "
                + "WHERE transfer_order_id = ?", order);
        confirm("bmlb", order, stale).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG392"));
        redispatch("bmcg", order, caseId, 1, 0).andExpect(status().isOk());
        confirm("bmlb", order, stale).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG392"));
        assertThat(lotStock(lotId, dest, "AVAILABLE")).isZero();
        assertThat(lotStock(lotId, dest, "IN_TRANSIT")).isEqualTo(2);
        redispatch("bmcg", order, caseId, 1, 1).andExpect(status().isOk());
        confirm("bmlb", order, stale).andExpect(status().isOk());
        assertThat(lotStock(lotId, dest, "AVAILABLE")).isEqualTo(2);
        assertThat(lotStock(lotId, source, "AVAILABLE")).isZero();
    }

    @Test
    void anOlderSeparateMakeupReservesItsOwnPartOfAWrongDelivery() throws Exception {
        lot(source, brake, 4, 100_000, null, "A");
        long order = dispatchedOrder(brake, 2);
        confirm("bmlb", order, received(order, 0, 2, 0)).andExpect(status().isOk());
        long caseId = caseFor(order, brake);
        setAwaitingRedispatch(order, 0);
        mvc.perform(post(ORDERS).header(HttpHeaders.AUTHORIZATION, signIn("bmkt"))
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of(
                                "sourceStoreId", source, "destStoreId", dest, "lines", List.of(Map.of(
                                        "productId", brake, "plannedQty", 1, "makeupForCaseId", caseId))))))
                .andExpect(status().isCreated());
        setAwaitingRedispatch(order, 2);
        redispatch("bmcg", order, caseId, 2, 0).andExpect(status().isConflict());
        redispatch("bmcg", order, caseId, 1, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].receivableQty").value(1))
                .andExpect(jsonPath("$.lines[0].awaitingRedispatchQty").value(0));
        confirm("bmlb", order, inspected(order, brake, 1, 0)).andExpect(status().isOk());
        redispatch("bmcg", order, caseId, 1, 1).andExpect(status().isConflict());
        arrive(order).andExpect(status().isConflict());
        assertThat(stock(source, brake, "available_qty")).isEqualTo(2);
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(1);
    }

    private void setAwaitingRedispatch(long order, int quantity) {
        jdbc.update("UPDATE transfer_order_line SET awaiting_redispatch_qty = ? WHERE transfer_order_id = ?",
                quantity, order);
    }

    private long caseFor(long order, long product) {
        return jdbc.queryForObject("SELECT id FROM discrepancy_case WHERE transfer_order_id = ? AND product_id = ?",
                Long.class, order, product);
    }

    private ResultActions redispatch(String user, long order, long caseId, int quantity, long expected) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/discrepancies/" + caseId + "/redispatch")
                .header(HttpHeaders.AUTHORIZATION, signIn(user)).contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("quantity", quantity, "expectedRedispatchedQty", expected))));
    }

    /** (1) 3 X + 2 Y for 5 X: short 2, wrong 2; a wrong item never counts as the part that did not come. */
    @Test
    void wrongItemsAreCountedApartFromTheShortage() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 3, 2, 0)).andExpect(status().isOk());

        view("owner", "/" + order).andExpect(jsonPath("$.lines[0].receivedQty").value(3))
                .andExpect(jsonPath("$.lines[0].shortageQty").value(2))
                .andExpect(jsonPath("$.lines[0].unresolvedQty").value(2))
                .andExpect(jsonPath("$.lines[0].wrongItemQty").value(2))
                .andExpect(jsonPath("$.lines[0].wrongPendingQty").value(2))
                .andExpect(jsonPath("$.discrepancies[0].shortQty").value(2))
                .andExpect(jsonPath("$.discrepancies[0].wrongItemQty").value(2));
        closingPreview(order).andExpect(jsonPath("$.lines[0].wrongPendingQty").value(2))
                .andExpect(jsonPath("$.lines[0].toLossQty").value(2))
                .andExpect(jsonPath("$.blockedBy", contains("MSG336", "MSG342")));
    }

    /**
     * (2), (3) The receiving BM records the wrong items with photos; GVHD 24/11: only the source BM's confirmation
     * moves Y, X is untouched. The Owner sees the phiếu but may not confirm it.
     */
    @Test
    void theSourceConfirmsAWrongItemReceiptAndOnlyThePartReceivedMoves() throws Exception {
        long brakes = lot(source, brake, 10, 100_000, null, "A");
        long older = lot(source, chain, 2, 200_000, today.plusDays(30), "X1");
        long matching = lot(source, chain, 5, 210_000, today.plusDays(90), "X2");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 3, 2, 0)).andExpect(status().isOk());

        record("bmlb", order, chain, 2, today.plusDays(90), uploaded("xich.jpg")).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].wrongPendingQty").value(0))
                .andExpect(jsonPath("$.lines[0].wrongAwaitingSourceQty").value(2))
                .andExpect(jsonPath("$.discrepancies[0].events[0].resolutionType").value("RECEIVED_AS_OTHER_PRODUCT"))
                .andExpect(jsonPath("$.discrepancies[0].events[0].receivedSku").value("XICH-XE"))
                .andExpect(jsonPath("$.discrepancies[0].events[0].status").value("AWAITING_SOURCE"))
                .andExpect(jsonPath("$.discrepancies[0].events[0].attachments[0].fileName").value("xich.jpg"));
        assertThat(stock(dest, chain, "available_qty")).isZero();
        assertThat(stock(source, chain, "available_qty")).isEqualTo(7);
        assertThat(recipients("TRANSFER_WRONG_ITEM")).contains(sourceManager.getId()).doesNotContain(owner.getId());

        pending("owner").andExpect(status().isOk()).andExpect(jsonPath("$[0].transferOrderId").value(order));
        pending("bmlb").andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        pending("nvcg").andExpect(status().isForbidden());
        long eventId = eventIdOf(pending().andExpect(status().isOk())
                .andExpect(jsonPath("$[0].transferOrderId").value(order))
                .andExpect(jsonPath("$[0].receivedSku").value("XICH-XE"))
                .andExpect(jsonPath("$[0].quantity").value(2))
                .andExpect(jsonPath("$[0].lots[0].lotId").value(matching))
                .andExpect(jsonPath("$[0].blockedCode").doesNotExist())
                .andExpect(jsonPath("$[0].attachments[0].fileName").value("xich.jpg")));
        confirmWrongItem("bmlb", order, eventId).andExpect(status().isForbidden());
        confirmWrongItem("owner", order, eventId).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        confirmWrongItem("bmcg", order, eventId).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].wrongAwaitingSourceQty").value(0))
                .andExpect(jsonPath("$.lines[0].shortageQty").value(2))
                .andExpect(jsonPath("$.discrepancies[0].events[0].status").value("CONFIRMED"));

        assertThat(jdbc.queryForObject("SELECT message FROM notification WHERE notification_type = "
                + "'TRANSFER_WRONG_ITEM' AND recipient_id = ? ORDER BY id DESC LIMIT 1", String.class,
                destManager.getId())).isEqualTo("Phiếu chuyển kho #" + order
                + ": cộng 2 XICH-XE vào kho Long Biên, trừ 2 ở kho Cầu Giấy.");
        assertThat(lotStock(matching, source, "AVAILABLE")).isEqualTo(3);
        assertThat(lotStock(older, source, "AVAILABLE")).isEqualTo(2);
        assertThat(lotStock(matching, dest, "AVAILABLE")).isEqualTo(2);
        // X is not touched: the 2 short stay in transit, the source keeps what is left after the dispatch.
        assertThat(lotStock(brakes, source, "AVAILABLE")).isEqualTo(5);
        assertThat(stock(dest, brake, "in_transit_qty")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_movement WHERE movement_type = 'TRANSFER_WRONG_ITEM'",
                Long.class)).isEqualTo(2);
        pending().andExpect(jsonPath("$").isEmpty());
        confirmWrongItem("bmcg", order, eventId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG29"));
    }

    /** (4) What open sales orders hold at the source is never given away. */
    @Test
    void stockHeldForASalesOrderIsNotGiven() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        lot(source, chain, 5, 200_000, null, "X1");
        long sale = jdbc.queryForObject("INSERT INTO sales_order (store_id, status, price_type, created_by) "
                + "VALUES (?, 'AWAITING_PICKING', 'RETAIL', ?) RETURNING id", Long.class, source, owner.getId());
        jdbc.update("INSERT INTO sales_order_line (sales_order_id, line_no, product_id, requested_qty, reference_price, "
                + "actual_unit_price) VALUES (?, 1, ?, 4, 300000, 300000)", sale, chain);
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 3, 2, 0)).andExpect(status().isOk());
        record("bmlb", order, chain, 2, null).andExpect(status().isOk());

        long eventId = eventIdOf(pending().andExpect(jsonPath("$[0].blockedCode").value("MSG339"))
                .andExpect(jsonPath("$[0].sourceSellableQty").value(1)));
        confirmWrongItem("bmcg", order, eventId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG339"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("còn 1, cần 2")));
        assertThat(stock(source, chain, "available_qty")).isEqualTo(5);
        assertThat(stock(dest, chain, "available_qty")).isZero();
    }

    /** (5) Not to be replaced: on closing the short X goes back to the source's available stock, the lots dispatched. */
    @Test
    void whatIsNotToBeReplacedGoesBackToTheSourceOnClosing() throws Exception {
        long soon = lot(source, brake, 3, 100_000, today.plusDays(30), "SOON");
        long later = lot(source, brake, 5, 100_000, today.plusDays(60), "LATER");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 3, 0, 0)).andExpect(status().isOk());

        decide("bmlb", order, "NO_REPLACEMENT", 2).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].noReplacementQty").value(2))
                .andExpect(jsonPath("$.lines[0].shortageQty").value(0))
                .andExpect(jsonPath("$.lines[0].unresolvedQty").value(0));
        closingPreview(order).andExpect(jsonPath("$.canClose").value(true))
                .andExpect(jsonPath("$.lines[0].toSourceQty").value(2))
                .andExpect(jsonPath("$.lines[0].toLossQty").value(0));
        close(order).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.lines[0].lossQty").value(0));

        assertThat(lotStock(soon, source, "AVAILABLE")).isZero();
        assertThat(lotStock(later, source, "AVAILABLE")).isEqualTo(5);
        assertThat(stock(dest, brake, "in_transit_qty")).isZero();
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_movement WHERE movement_type = "
                + "'TRANSFER_SHORT_RETURNED'", Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM discrepancy_resolution_event WHERE resolution_type = "
                + "'NO_REPLACEMENT' AND confirmed_at IS NOT NULL", Long.class)).isEqualTo(1);
    }

    /** (6) What nobody chose anything for is lost on closing; the Owner was told on the acknowledgement. */
    @Test
    void theShortPartNobodyDecidedOnIsLostOnClosing() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 3, 0, 0)).andExpect(status().isOk());

        close(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG336"));
        action("bmlb", order, "/discrepancy-acknowledgement").andExpect(status().isOk());
        action("bmcg", order, "/reconciliation-confirmation").andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT message FROM notification WHERE notification_type = "
                + "'TRANSFER_DISCREPANCY_ACKNOWLEDGED' AND recipient_id = ?", String.class, owner.getId()))
                .contains("Sẽ tính là mất khi đóng: MA-PHANH x2");
        close(order).andExpect(status().isOk()).andExpect(jsonPath("$.lines[0].lossQty").value(2))
                .andExpect(jsonPath("$.lines[0].shortageQty").value(0));

        assertThat(stock(dest, brake, "in_transit_qty")).isZero();
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(3);
        assertThat(stock(source, brake, "available_qty")).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT reason FROM stock_movement WHERE movement_type = 'ADJUSTMENT' "
                + "AND transfer_order_id = ?", String.class, order)).isEqualTo("Mất khi điều chuyển");
    }

    /** (7) 5 X + 1 Y: nothing short; the order closes once the wrong item's receipt is confirmed. */
    @Test
    void aWrongItemOnTopOfAFullDeliveryOnlyWaitsForItsReceipt() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        lot(source, chain, 3, 200_000, null, "X1");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 5, 1, 0)).andExpect(status().isOk());
        view("owner", "/" + order).andExpect(jsonPath("$.lines[0].shortageQty").value(0))
                .andExpect(jsonPath("$.lines[0].wrongItemQty").value(1));

        action("bmlb", order, "/discrepancy-acknowledgement").andExpect(status().isOk());
        // Review 25/11: the source confirms only once every wrong item is settled.
        action("bmcg", order, "/reconciliation-confirmation").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG342"));
        close(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG363"));
        record("bmlb", order, chain, 1, null).andExpect(status().isOk());
        action("bmcg", order, "/reconciliation-confirmation").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG342"));
        close(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG363"));
        confirmWrongItem("bmcg", order, eventIdOf(pending())).andExpect(status().isOk());
        action("bmcg", order, "/reconciliation-confirmation").andExpect(status().isOk());
        close(order).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));

        assertThat(stock(dest, brake, "available_qty")).isEqualTo(5);
        assertThat(stock(dest, chain, "available_qty")).isEqualTo(1);
        assertThat(stock(source, chain, "available_qty")).isEqualTo(2);
    }

    /**
     * GVHD 24/11: 2 chains came with a full delivery; the receiving store keeps 1 on a phiếu the source confirms and
     * hands 1 back. Nothing moves for the one handed back, and the order closes.
     */
    @Test
    void aWrongItemIsPartlyKeptAndPartlyHandedBack() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        lot(source, chain, 3, 200_000, null, "X1");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 5, 2, 0)).andExpect(status().isOk());
        action("bmlb", order, "/discrepancy-acknowledgement").andExpect(status().isOk());
        record("bmlb", order, chain, 1, null).andExpect(status().isOk());

        handBack("bmcg", order, 1).andExpect(status().isForbidden());
        handBack("owner", order, 1).andExpect(status().isForbidden());
        handBack("bmlb", order, 2).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG362"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Chỉ còn 1")));
        handBack("bmlb", order, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].wrongPendingQty").value(0))
                .andExpect(jsonPath("$.lines[0].wrongReturnedQty").value(0))
                .andExpect(jsonPath("$.lines[0].wrongAwaitingSourceQty").value(2))
                .andExpect(jsonPath("$.discrepancies[0].events[1].resolutionType").value("WRONG_ITEM_RETURNED"))
                .andExpect(jsonPath("$.discrepancies[0].events[1].status").value("AWAITING_SOURCE"))
                .andExpect(jsonPath("$.discrepancies[0].events[1].receivedSku").value("XICH-XE"));
        assertThat(recipients("TRANSFER_WRONG_ITEM")).contains(sourceManager.getId());
        close(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG363"));
        // Review 25/11 (R-14): the hand-back waits for the source's BM too, and blocks its confirmation until then.
        pending().andExpect(jsonPath("$[0].resolutionType").value("WRONG_ITEM_RETURNED"))
                .andExpect(jsonPath("$[0].lots").isEmpty())
                .andExpect(jsonPath("$[1].resolutionType").value("RECEIVED_AS_OTHER_PRODUCT"));
        confirmWrongItem("bmcg", order, eventIdOf(pending())).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].wrongReturnedQty").value(1))
                .andExpect(jsonPath("$.lines[0].wrongAwaitingSourceQty").value(1));
        assertThat(recipients("TRANSFER_WRONG_ITEM")).contains(destManager.getId());
        action("bmcg", order, "/reconciliation-confirmation").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG342"));
        confirmWrongItem("bmcg", order, eventIdOf(pending())).andExpect(status().isOk());
        action("bmcg", order, "/reconciliation-confirmation").andExpect(status().isOk());
        close(order).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));

        assertThat(stock(dest, chain, "available_qty")).isEqualTo(1);
        assertThat(stock(source, chain, "available_qty")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_movement WHERE discrepancy_resolution_event_id = "
                + "(SELECT id FROM discrepancy_resolution_event WHERE resolution_type = 'WRONG_ITEM_RETURNED')",
                Long.class)).isZero();
    }

    /**
     * Review 25/11 (R-14, PM): the source's BM rejects a hand-back with a reason; the items are undecided again. A
     * hand-back still awaiting the source does not stop the Owner's "receiver miscounted", which cancels it.
     */
    @Test
    void theSourceRejectsAHandBackAndTheOwnerMayStillCorrectTheLine() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        lot(source, chain, 3, 200_000, null, "X1");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 4, 1, 0)).andExpect(status().isOk());
        handBack("bmlb", order, 1).andExpect(status().isOk());
        long eventId = eventIdOf(pending());

        reject("bmlb", order, eventId, "Đã trả").andExpect(status().isForbidden());
        reject("bmcg", order, eventId, "Kho chưa nhận lại xích").andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].wrongPendingQty").value(1))
                .andExpect(jsonPath("$.lines[0].wrongAwaitingSourceQty").value(0))
                .andExpect(jsonPath("$.lines[0].wrongReturnedQty").value(0))
                .andExpect(jsonPath("$.discrepancies[0].events[0].status").value("REJECTED"))
                .andExpect(jsonPath("$.discrepancies[0].events[0].rejectionReason").value("Kho chưa nhận lại xích"));
        assertThat(recipients("TRANSFER_WRONG_ITEM")).contains(destManager.getId());
        pending().andExpect(jsonPath("$").isEmpty());

        handBack("bmlb", order, 1).andExpect(status().isOk());
        long caseId = jdbc.queryForObject("SELECT id FROM discrepancy_case WHERE transfer_order_id = ?", Long.class,
                order);
        miscount("owner", order, caseId, "Đếm nhầm").andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].receiverMiscounted").value(true));
        assertThat(jdbc.queryForList("SELECT status FROM discrepancy_resolution_event WHERE resolution_type = "
                + "'WRONG_ITEM_RETURNED' ORDER BY id", String.class)).containsExactly("REJECTED", "CANCELLED");
        assertThat(stock(source, chain, "available_qty")).isEqualTo(3);
    }

    /** (8) Excess is accepted on closing when the source has it, and blocks closing when it does not. */
    @Test
    void excessIsAcceptedOnClosingOrBlocksItWhenTheSourceIsShort() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 6, 0, 0)).andExpect(status().isOk());
        closingPreview(order).andExpect(jsonPath("$.canClose").value(true))
                .andExpect(jsonPath("$.lines[0].excessToAcceptQty").value(1));
        close(order).andExpect(status().isOk());
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(6);
        assertThat(stock(source, brake, "available_qty")).isEqualTo(4);

        long empty = dispatchedOrder(brake, 4);
        confirm("bmlb", empty, received(empty, 5, 0, 0)).andExpect(status().isOk());
        closingPreview(empty).andExpect(jsonPath("$.canClose").value(false))
                .andExpect(jsonPath("$.blockedBy", contains("MSG339")));
        close(empty).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG339"));
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(10);
    }

    /** (9) The receiver miscounted: the destination gets what was dispatched, the source and the receipt stay. */
    @Test
    void theOwnerCorrectsALineTheReceiverMiscounted() throws Exception {
        long brakes = lot(source, brake, 10, 100_000, null, "A");
        lot(source, chain, 5, 200_000, null, "X1");
        long order = dispatchedOrder(brake, 5);
        long receipt = received(order, 3, 1, 1);
        confirm("bmlb", order, receipt).andExpect(status().isOk());
        record("bmlb", order, chain, 1, null).andExpect(status().isOk());
        long caseId = jdbc.queryForObject("SELECT id FROM discrepancy_case WHERE transfer_order_id = ?", Long.class,
                order);

        miscount("owner", order, caseId, "  ").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG343"));
        miscount("bmlb", order, caseId, "Đếm nhầm").andExpect(status().isForbidden());
        miscount("owner", order, caseId, "Đếm nhầm").andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].receivedQty").value(5))
                .andExpect(jsonPath("$.lines[0].receiverMiscounted").value(true))
                .andExpect(jsonPath("$.lines[0].shortageQty").value(0))
                .andExpect(jsonPath("$.lines[0].damagedQty").value(0))
                .andExpect(jsonPath("$.lines[0].wrongItemQty").value(0))
                .andExpect(jsonPath("$.discrepancies[0].status").value("CLOSED"));

        assertThat(lotStock(brakes, dest, "AVAILABLE")).isEqualTo(5);
        assertThat(stock(dest, brake, "in_transit_qty")).isZero();
        assertThat(stock(source, brake, "available_qty")).isEqualTo(5);
        assertThat(stock(dest, chain, "available_qty")).isZero();
        assertThat(stock(source, chain, "available_qty")).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT status FROM discrepancy_resolution_event WHERE resolution_type = "
                + "'RECEIVED_AS_OTHER_PRODUCT'", String.class)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForMap("SELECT passed_qty, damaged_qty, wrong_item_qty FROM goods_receipt_note_line "
                + "WHERE goods_receipt_note_id = ?", receipt)).containsEntry("passed_qty", 3)
                .containsEntry("damaged_qty", 1).containsEntry("wrong_item_qty", 1);
        assertThat(recipients("TRANSFER_RECEIVER_MISCOUNT")).contains(destManager.getId(), sourceManager.getId());
        pending().andExpect(jsonPath("$").isEmpty());
        close(order).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(5);
    }

    /** Review 23/11 R-02 (PM Q1): a late delivery is not lost; the order closes only once it has arrived. */
    @Test
    void aLateDeliveryMustArriveBeforeTheOrderCloses() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 3, 0, 0)).andExpect(status().isOk());
        decide("bmlb", order, "LATE_DELIVERY", 2).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].latePendingQty").value(2));
        action("bmlb", order, "/discrepancy-acknowledgement").andExpect(status().isOk());
        action("bmcg", order, "/reconciliation-confirmation").andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT message FROM notification WHERE notification_type = "
                + "'TRANSFER_DISCREPANCY_ACKNOWLEDGED' AND recipient_id = ?", String.class, owner.getId()))
                .doesNotContain("Sẽ tính là mất");

        closingPreview(order).andExpect(jsonPath("$.canClose").value(false))
                .andExpect(jsonPath("$.blockedBy", contains("MSG348")))
                .andExpect(jsonPath("$.lines[0].latePendingQty").value(2))
                .andExpect(jsonPath("$.lines[0].toLossQty").value(0));
        close(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG348"));
        assertThat(stock(dest, brake, "in_transit_qty")).isEqualTo(2);

        confirm("bmlb", order, received(order, 2, 0, 0)).andExpect(status().isOk());
        close(order).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.lines[0].lossQty").value(0));
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(5);
        assertThat(stock(dest, brake, "in_transit_qty")).isZero();
    }

    /** Review 23/11 R-01: a line counted above what was dispatched can be corrected too; its excess is void. */
    @Test
    void theOwnerCorrectsALineCountedAboveWhatWasDispatched() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        long receipt = received(order, 6, 0, 0);
        confirm("bmlb", order, receipt).andExpect(status().isOk());
        long caseId = jdbc.queryForObject("SELECT id FROM discrepancy_case WHERE transfer_order_id = ? "
                + "AND status = 'OPEN'", Long.class, order);

        miscount("owner", order, caseId, "Kho nhận đếm dư 1").andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].receivedQty").value(5))
                .andExpect(jsonPath("$.lines[0].receiverMiscounted").value(true))
                .andExpect(jsonPath("$.discrepancies[0].status").value("CLOSED"));
        assertThat(jdbc.queryForObject("SELECT excess_decision FROM goods_receipt_note_line "
                + "WHERE goods_receipt_note_id = ?", String.class, receipt)).isEqualTo("REJECTED");
        closingPreview(order).andExpect(jsonPath("$.canClose").value(true))
                .andExpect(jsonPath("$.lines[0].excessToAcceptQty").value(0));
        close(order).andExpect(status().isOk());
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(5);
        assertThat(stock(source, brake, "available_qty")).isEqualTo(5);
    }

    /** (9) Once Y has moved on a confirmed wrong item receipt, the line can no longer be corrected. */
    @Test
    void aConfirmedWrongItemReceiptStopsTheCorrection() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        lot(source, chain, 5, 200_000, null, "X1");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 4, 1, 0)).andExpect(status().isOk());
        record("bmlb", order, chain, 1, null).andExpect(status().isOk());
        confirmWrongItem("bmcg", order, eventIdOf(pending())).andExpect(status().isOk());
        long caseId = jdbc.queryForObject("SELECT id FROM discrepancy_case WHERE transfer_order_id = ?", Long.class,
                order);

        miscount("owner", order, caseId, "Đếm nhầm").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG344"));
        assertThat(stock(dest, brake, "in_transit_qty")).isEqualTo(1);
    }

    /**
     * GVHD 24/11: the source BM rejects a phiếu with a reason; nothing moves, the items are undecided again and the
     * receiving BM is told. They record them again, and that phiếu can be confirmed.
     */
    @Test
    void theSourceRejectsAWrongItemReceiptWithAReason() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        lot(source, chain, 5, 200_000, null, "X1");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 3, 2, 0)).andExpect(status().isOk());
        record("bmlb", order, chain, 2, null).andExpect(status().isOk());
        long eventId = eventIdOf(pending());

        reject("bmcg", order, eventId, "  ").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG361"));
        reject("owner", order, eventId, "Không phải hàng của kho").andExpect(status().isForbidden());
        reject("bmlb", order, eventId, "Không phải hàng của kho").andExpect(status().isForbidden());
        reject("bmcg", order, eventId, "Kho không xuất xích").andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].wrongPendingQty").value(2))
                .andExpect(jsonPath("$.lines[0].wrongAwaitingSourceQty").value(0))
                .andExpect(jsonPath("$.discrepancies[0].events[0].status").value("REJECTED"))
                .andExpect(jsonPath("$.discrepancies[0].events[0].rejectionReason").value("Kho không xuất xích"))
                .andExpect(jsonPath("$.discrepancies[0].events[0].rejectedBy.id").value(sourceManager.getId()));
        assertThat(recipients("TRANSFER_WRONG_ITEM")).contains(destManager.getId());
        assertThat(stock(source, chain, "available_qty")).isEqualTo(5);
        pending().andExpect(jsonPath("$").isEmpty());
        reject("bmcg", order, eventId, "Lần nữa").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG29"));
        confirmWrongItem("bmcg", order, eventId).andExpect(status().isConflict());

        record("bmlb", order, chain, 2, null).andExpect(status().isOk());
        confirmWrongItem("bmcg", order, eventIdOf(pending())).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].wrongConfirmedQty").value(2));
        assertThat(stock(dest, chain, "available_qty")).isEqualTo(2);
    }

    /** (10), (11) Returns and losses are no longer decided; only the receiving store's BM or the Owner records. */
    @Test
    void whoMayDecideAndRecordAndWhatIsNoLongerOffered() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, received(order, 3, 2, 0)).andExpect(status().isOk());

        decide("owner", order, "RETURN_TO_SOURCE", 1).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG345"));
        decide("bmlb", order, "LOSS", 1).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG345"));
        decide("bmcg", order, "LATE_DELIVERY", 1).andExpect(status().isForbidden());
        record("bmcg", order, chain, 1, null).andExpect(status().isForbidden());
        record("nvlb", order, chain, 1, null).andExpect(status().isForbidden());
        record("bmlb", order, brake, 1, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG310"));
        record("bmlb", order, chain, 3, null).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG309"));
        pending("nvlb").andExpect(status().isForbidden());
    }

    /** Arrives and is inspected: {@code passed} X good, {@code damaged} X damaged, {@code wrong} wrong items. */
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

    @SafeVarargs
    private ResultActions record(String username, long order, long received, int quantity, LocalDate expiry,
                                 Map<String, Object>... files) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        if (files.length > 0) {
            body.put("files", List.of(files));
        }
        body.put("productId", brake);
        body.put("receivedProductId", received);
        body.put("quantity", quantity);
        if (expiry != null) {
            body.put("expiryDate", expiry.toString());
        }
        return mvc.perform(post(ORDERS + "/" + order + "/wrong-items").header(HttpHeaders.AUTHORIZATION,
                signIn(username)).contentType(MediaType.APPLICATION_JSON).content(json(body)));
    }

    private ResultActions handBack(String username, long order, int quantity) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/wrong-items/returns")
                .header(HttpHeaders.AUTHORIZATION, signIn(username)).contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("productId", brake, "receivedProductId", chain, "quantity", quantity,
                        "note", "Trả xích cho kho gửi"))));
    }

    private ResultActions decide(String username, long order, String decision, int quantity) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/discrepancy/decisions")
                .header(HttpHeaders.AUTHORIZATION, signIn(username)).contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("productId", brake, "decision", decision, "quantity", quantity))));
    }

    private ResultActions miscount(String username, long order, long caseId, String reason) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/discrepancies/" + caseId + "/receiver-miscount")
                .header(HttpHeaders.AUTHORIZATION, signIn(username)).contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("reason", reason))));
    }

    /** What the source's BM has to confirm or reject. */
    private ResultActions pending() throws Exception {
        return pending("bmcg");
    }

    private ResultActions pending(String username) throws Exception {
        return mvc.perform(get(ORDERS + "/wrong-items/pending").header(HttpHeaders.AUTHORIZATION, signIn(username)));
    }

    private ResultActions reject(String username, long order, long eventId, String reason) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/wrong-items/" + eventId + "/reject")
                .header(HttpHeaders.AUTHORIZATION, signIn(username)).contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("reason", reason))));
    }

    private ResultActions confirmWrongItem(String username, long order, long eventId) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/wrong-items/" + eventId + "/confirm")
                .header(HttpHeaders.AUTHORIZATION, signIn(username)));
    }

    private ResultActions closingPreview(long order) throws Exception {
        return view("owner", "/" + order + "/closing-preview");
    }

    private ResultActions close(long order) throws Exception {
        return action("owner", order, "/close");
    }

    private ResultActions action(String username, long order, String action) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + action).header(HttpHeaders.AUTHORIZATION, signIn(username)));
    }

    private List<Long> recipients(String type) {
        return jdbc.queryForList("SELECT recipient_id FROM notification WHERE notification_type = ?", Long.class, type);
    }

    private static long eventIdOf(ResultActions pending) throws Exception {
        String body = pending.andReturn().getResponse().getContentAsString();
        return ((Number) com.jayway.jsonpath.JsonPath.read(body, "$[0].eventId")).longValue();
    }
}
