package fu.hl.g64.motorflow.transfer;

import com.jayway.jsonpath.JsonPath;
import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.support.QueryCounter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** UC-106, UC-43, UC-44 for a transfer arriving at its destination. */
class TransferReceiptApiTest extends TransferFlowTestData {

    @Autowired
    private QueryCounter queries;

    @Test
    void fullReceiptMovesTheOrdersLotsIntoAvailable() throws Exception {
        long soon = lot(source, brake, 3, 100_000, today.plusDays(10), "SOM");
        long later = lot(source, brake, 10, 120_000, today.plusDays(90), "MUON");
        long order = dispatchedOrder(brake, 5);

        long receipt = arrive("bmlb", order);
        receiptView("nvlb", order, receipt).andExpect(status().isForbidden());
        assign("bmlb", "INSPECTION", receipt, destStaff).andExpect(status().isOk());
        receiptView("nvlb", order, receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].documentQty").value(5));
        result("nvlb", order, receipt, brake, 5, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_CONFIRMATION"));
        confirm("bmlb", order, receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        assertThat(stock(dest, brake, "available_qty")).isEqualTo(5);
        assertThat(stock(dest, brake, "in_transit_qty")).isZero();
        assertThat(lotStock(soon, dest, "AVAILABLE")).isEqualTo(3);
        assertThat(lotStock(later, dest, "AVAILABLE")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_movement WHERE movement_type = 'TRANSFER_RECEIPT' "
                + "AND goods_receipt_note_id = ?", Long.class, receipt)).isEqualTo(4);
        view("bmkt", "/" + order).andExpect(jsonPath("$.status").value("RECONCILING"))
                .andExpect(jsonPath("$.lines[0].receivedQty").value(5))
                .andExpect(jsonPath("$.lines[0].unresolvedQty").value(0))
                .andExpect(jsonPath("$.discrepancies").isEmpty());
        assertThat(recipients("TRANSFER_RECEIVED")).containsExactly(coordinatorId());
        assertThat(recipients("TRANSFER_DISCREPANCY")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT status FROM warehouse_task WHERE goods_receipt_note_id = ? "
                + "AND status <> 'CANCELLED'",
                String.class, receipt)).isEqualTo("DONE");

        confirm("bmlb", order, receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmedByName").value("Test bmlb"));
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(5);
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG210"));
    }

    @Test
    void shortReceiptOpensACaseAndTheRestStaysInTransit() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);

        long receipt = inspected(order, brake, 3, 0);
        confirm("bmlb", order, receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmedByName").value("Test bmlb"));

        assertThat(stock(dest, brake, "available_qty")).isEqualTo(3);
        assertThat(stock(dest, brake, "in_transit_qty")).isEqualTo(2);
        view("owner", "/" + order).andExpect(jsonPath("$.lines[0].unresolvedQty").value(2))
                .andExpect(jsonPath("$.discrepancies[0].shortQty").value(2))
                .andExpect(jsonPath("$.discrepancies[0].status").value("OPEN"));
        assertThat(recipients("TRANSFER_DISCREPANCY")).containsExactlyInAnyOrder(owner.getId(), coordinatorId());

        // Only the one unit explicitly chosen for late delivery may arrive.
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG395"));
        chooseLate(order, brake, 1).andExpect(status().isOk());
        long late = arrive("bmlb", order);
        receiptView("bmlb", order, late).andExpect(jsonPath("$.lines[0].documentQty").value(1));
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG211"));
        assign("bmlb", "INSPECTION", late, destStaff).andExpect(status().isOk());
        result("nvlb", order, late, brake, 1, 0).andExpect(status().isOk());
        confirm("bmlb", order, late).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM discrepancy_case", Long.class)).isEqualTo(1);
        view("owner", "/" + order).andExpect(jsonPath("$.lines[0].unresolvedQty").value(1));
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG395"));
    }

    @Test
    void ordinaryShortageOnlyReopensForTheQuantityExplicitlyMarkedLate() throws Exception {
        long lotId = lot(source, brake, 4, 100_000, null, "A");
        lot(source, chain, 2, 200_000, null, "B");
        long order = dispatchedOrder(brake, 4, chain, 2);
        confirm("bmlb", order, inspected(order, brake, 2, 0, chain, 1, 0)).andExpect(status().isOk());
        view("bmlb", "/" + order).andExpect(jsonPath("$.lines[0].receivableQty").value(0))
                .andExpect(jsonPath("$.lines[0].awaitingLateDecisionQty").value(2));
        assign("bmlb", "TRANSFER_RECEIVING", order, destStaff).andExpect(status().isConflict());
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG395"));
        chooseLate(order, brake, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].receivableQty").value(1))
                .andExpect(jsonPath("$.lines[0].awaitingLateDecisionQty").value(1))
                .andExpect(jsonPath("$.lines[1].receivableQty").value(0));
        assign("bmlb", "TRANSFER_RECEIVING", order, destStaff).andExpect(status().isOk());
        arriveAs("nvlb", order, arrivalNote()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.lines.length()").value(1))
                .andExpect(jsonPath("$.lines[0].productId").value(brake))
                .andExpect(jsonPath("$.lines[0].documentQty").value(1));
        long late = jdbc.queryForObject("SELECT max(id) FROM goods_receipt_note", Long.class);
        result("nvlb", order, late, brake, 1, 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG392"));
        result("nvlb", order, late, brake, 1, 0).andExpect(status().isOk());
        confirm("bmlb", order, late).andExpect(status().isOk());
        confirm("bmlb", order, late).andExpect(status().isOk());
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG395"));
        assertThat(lotStock(lotId, dest, "AVAILABLE")).isEqualTo(3);
        assertThat(lotStock(lotId, dest, "IN_TRANSIT")).isEqualTo(1);
        assertThat(lotStock(lotId, source, "AVAILABLE")).isZero();
        chooseLate(order, brake, 1).andExpect(status().isOk());
        confirm("bmlb", order, inspected(order, brake, 1, 0)).andExpect(status().isOk());
        assertThat(lotStock(lotId, dest, "AVAILABLE")).isEqualTo(4);
        assertThat(lotStock(lotId, dest, "IN_TRANSIT")).isZero();
        assertThat(stock(dest, chain, "in_transit_qty")).isEqualTo(1);
    }

    @Test
    void alreadySubmittedShortReceiptNeedsALateDecisionBeforePosting() throws Exception {
        lot(source, brake, 4, 100_000, null, "A");
        long order = dispatchedOrder(brake, 4);
        confirm("bmlb", order, inspected(order, brake, 2, 0)).andExpect(status().isOk());
        chooseLate(order, brake, 2).andExpect(status().isOk());
        long stale = inspected(order, brake, 2, 0);
        // Simulate a receipt already submitted before a late decision was required.
        jdbc.update("DELETE FROM discrepancy_resolution_event WHERE discrepancy_case_id IN "
                + "(SELECT id FROM discrepancy_case WHERE transfer_order_id = ?) AND confirmed_at IS NULL "
                + "AND resolution_type = 'LATE_DELIVERY_RECEIVED'", order);
        confirm("bmlb", order, stale).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG392"));
        chooseLate(order, brake, 1).andExpect(status().isOk());
        confirm("bmlb", order, stale).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG392"));
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(2);
        chooseLate(order, brake, 1).andExpect(status().isOk());
        confirm("bmlb", order, stale).andExpect(status().isOk());
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(4);
        assertThat(stock(source, brake, "available_qty")).isZero();
    }

    @Test
    void damagedGoodsLeaveTransitWithoutEnteringReceivingStock() throws Exception {
        long only = lot(source, brake, 3, 100_000, null, "A");
        long order = dispatchedOrder(brake, 3);

        long receipt = inspected(order, brake, 2, 1);
        confirm("bmlb", order, receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmedByName").value("Test bmlb"));

        assertThat(lotStock(only, dest, "AVAILABLE")).isEqualTo(2);
        assertThat(lotStock(only, dest, "DAMAGED")).isZero();
        assertThat(stock(dest, brake, "damaged_qty")).isZero();
        assertThat(jdbc.queryForList("SELECT stock_status || ':' || quantity_change FROM stock_movement WHERE "
                + "goods_receipt_note_id = ? ORDER BY quantity_change", String.class, receipt))
                .containsExactly("IN_TRANSIT:-2", "IN_TRANSIT:-1", "AVAILABLE:2");
        view("owner", "/" + order).andExpect(jsonPath("$.lines[0].receivedQty").value(2))
                .andExpect(jsonPath("$.lines[0].damagedQty").value(1))
                .andExpect(jsonPath("$.lines[0].unresolvedQty").value(0));
    }

    /**
     * PM 23/11 (test DC-0066): dispatched 5, recorded passed 3 and damaged 20. Damaged fills the dispatch first (5,
     * written off from transit), the 3 passed are excess, and the 15 damaged above the dispatch stay on the receipt
     * only: no stock moves for them in either store.
     */
    @Test
    void damagedAboveTheDispatchStaysOnTheReceiptOnly() throws Exception {
        long only = lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        long receipt = arrive("bmlb", order);
        assign("bmlb", "INSPECTION", receipt, destStaff).andExpect(status().isOk());

        result("nvlb", order, receipt, brake, 3, 20).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].damagedQty").value(5))
                .andExpect(jsonPath("$.lines[0].damagedBeyondQty").value(15))
                .andExpect(jsonPath("$.lines[0].excessQty").value(3));
        confirm("bmlb", order, receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmedByName").value("Test bmlb"));

        assertThat(lotStock(only, dest, "IN_TRANSIT")).isZero();
        assertThat(lotStock(only, dest, "AVAILABLE")).isZero();
        assertThat(stock(dest, brake, "damaged_qty")).isZero();
        assertThat(jdbc.queryForList("SELECT stock_status || ':' || quantity_change FROM stock_movement WHERE "
                + "goods_receipt_note_id = ?", String.class, receipt)).containsExactly("IN_TRANSIT:-5");
        view("owner", "/" + order).andExpect(jsonPath("$.lines[0].damagedQty").value(5))
                .andExpect(jsonPath("$.lines[0].extraReceivedQty").value(3))
                .andExpect(jsonPath("$.lines[0].unresolvedQty").value(0));
    }

    /** Review FE PR #44 R-01: dispatched 10, passed 7, wrong item 1, damaged 1. */
    @Test
    void aWrongItemIsRecordedButTheExpectedPartStaysUnresolved() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 10);
        long receipt = arrive("bmlb", order);
        assign("bmlb", "INSPECTION", receipt, destStaff).andExpect(status().isOk());

        mvc.perform(put(ORDERS + "/" + order + "/receipts/" + receipt + "/result")
                        .header(HttpHeaders.AUTHORIZATION, signIn("nvlb")).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("inspectionNote", "1 hộp bugi giao nhầm, 1 má phanh nứt.",
                                "lines", List.of(Map.of("productId", brake, "passedQty", 7, "wrongItemQty", 1,
                                        "damagedQty", 1))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].deliveredQty").value(9))
                .andExpect(jsonPath("$.lines[0].passedQty").value(7))
                .andExpect(jsonPath("$.lines[0].wrongItemQty").value(1))
                .andExpect(jsonPath("$.lines[0].damagedQty").value(1));
        assertThat(jdbc.queryForMap("SELECT delivered_qty, wrong_item_qty FROM goods_receipt_note_line "
                + "WHERE goods_receipt_note_id = ?", receipt))
                .containsEntry("delivered_qty", 9).containsEntry("wrong_item_qty", 1);
        receiptView("nvlb", order, receipt).andExpect(jsonPath("$.lines[0].wrongItemQty").value(1));

        confirm("bmlb", order, receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmedByName").value("Test bmlb"));

        // Only the part itself leaves transit; the wrong item is another part, so 2 brakes stay unresolved.
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(7);
        assertThat(stock(dest, brake, "damaged_qty")).isZero();
        assertThat(stock(dest, brake, "in_transit_qty")).isEqualTo(2);
        view("owner", "/" + order).andExpect(jsonPath("$.lines[0].receivedQty").value(7))
                .andExpect(jsonPath("$.lines[0].damagedQty").value(1))
                .andExpect(jsonPath("$.lines[0].unresolvedQty").value(2))
                .andExpect(jsonPath("$.discrepancies[0].shortQty").value(2));
    }

    /** A wrong item is a discrepancy, so the result needs an inspection note (G06). */
    @Test
    void aWrongItemNeedsAnInspectionNote() throws Exception {
        lot(source, brake, 5, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        long receipt = arrive("bmlb", order);
        assign("bmlb", "INSPECTION", receipt, destStaff).andExpect(status().isOk());

        mvc.perform(put(ORDERS + "/" + order + "/receipts/" + receipt + "/result")
                        .header(HttpHeaders.AUTHORIZATION, signIn("nvlb")).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("lines", List.of(Map.of("productId", brake, "passedQty", 4,
                                "wrongItemQty", 1, "damagedQty", 0))))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG265"));
    }

    @Test
    void excessStaysOutOfStockAndTheOwnerIsTold() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 2);
        long receipt = arrive("bmlb", order);
        assign("bmlb", "INSPECTION", receipt, destStaff).andExpect(status().isOk());

        result("nvlb", order, receipt, brake, 3, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].excessQty").value(1));
        confirm("bmlb", order, receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmedByName").value("Test bmlb"));

        assertThat(stock(dest, brake, "available_qty")).isEqualTo(2);
        assertThat(stock(source, brake, "available_qty")).isEqualTo(8);
        view("owner", "/" + order).andExpect(jsonPath("$.lines[0].receivedQty").value(2))
                .andExpect(jsonPath("$.lines[0].extraReceivedQty").value(1))
                .andExpect(jsonPath("$.lines[0].legacyExcessQty").value(0))
                .andExpect(jsonPath("$.lines[0].unresolvedQty").value(0));
        view("nvlb", "/" + order).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].legacyExcessQty").isEmpty());
        assertThat(recipients("TRANSFER_EXCESS_RECEIVED")).containsExactly(owner.getId());
    }

    @Test
    void twoOrdersOfOnePartEachReceiveTheirOwnLots() throws Exception {
        long soon = lot(source, brake, 3, 100_000, today.plusDays(10), "SOM");
        long later = lot(source, brake, 10, 120_000, today.plusDays(90), "MUON");
        long first = dispatchedOrder(brake, 2);
        long second = dispatchedOrder(brake, 2);

        confirm("bmlb", second, inspected(second, brake, 2, 0)).andExpect(status().isOk());

        assertThat(lotStock(soon, dest, "AVAILABLE")).isEqualTo(1);
        assertThat(lotStock(later, dest, "AVAILABLE")).isEqualTo(1);
        assertThat(lotStock(soon, dest, "IN_TRANSIT")).isEqualTo(2);
        assertThat(lotStock(later, dest, "IN_TRANSIT")).isZero();

        confirm("bmlb", first, inspected(first, brake, 2, 0)).andExpect(status().isOk());
        assertThat(lotStock(soon, dest, "AVAILABLE")).isEqualTo(3);
        assertThat(stock(dest, brake, "in_transit_qty")).isZero();
    }

    @Test
    void whoMayRecordAndConfirm() throws Exception {
        UserAccount secondDestManager = createUser("bmlb2", Role.BRANCH_MANAGER, dest);
        lot(source, brake, 10, 100_000, null, "A");
        long order = createOrder(brake, 2);
        arrive(order).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG29"));
        assign("bmcg", "DISPATCH_PREPARATION", order, sourceStaff).andExpect(status().isOk());
        prepare("nvcg", order, brake, 2).andExpect(status().isOk());
        dispatch("bmcg", order, brake, 2).andExpect(status().isOk());

        arriveAs("bmcg", order, arrivalNote())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        arriveAs("owner", order, arrivalNote())
                .andExpect(status().isForbidden());
        long receipt = arrive("bmlb", order);
        result("nvlb", order, receipt, brake, 2, 0).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        assign("bmlb", "INSPECTION", receipt, destStaff).andExpect(status().isOk());
        result("nvlb", order, receipt, brake, 1, 0).andExpect(status().isOk());

        confirm("bmcg", order, receipt).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        confirm("owner", order, receipt).andExpect(status().isForbidden());
        confirm("bmlb2", 999_999, receipt).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MSG175"));
        assertThat(stock(dest, brake, "available_qty")).isZero();

        mvc.perform(post(ORDERS + "/" + order + "/receipts/" + receipt + "/recount")
                        .header(HttpHeaders.AUTHORIZATION, signIn("bmlb2")).contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("reason", "Đếm lại thùng 2"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("AWAITING_RECOUNT"));
        assertThat(recipients("TRANSFER_RECEIPT_RECOUNT")).containsExactly(destStaff.getId());
        result("nvlb", order, receipt, brake, 2, 0).andExpect(status().isOk());
        confirm("bmlb2", order, receipt).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification WHERE notification_type = 'TASK_SELF_CONFIRMED'",
                Long.class)).isZero();
        assertThat(stock(dest, brake, "available_qty")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT confirmed_by FROM goods_receipt_note WHERE id = ?", Long.class, receipt))
                .isEqualTo(secondDestManager.getId());
        result("nvlb", order, receipt, brake, 2, 0).andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------------------------------------------------

    private List<Long> recipients(String type) {
        return jdbc.queryForList("SELECT recipient_id FROM notification WHERE notification_type = ?", Long.class, type);
    }

    private long coordinatorId() {
        return jdbc.queryForObject("SELECT id FROM user_account WHERE username = 'bmkt'", Long.class);
    }

    /** No N+1: the receiving list runs as many queries for three transfer orders as for one. */
    @Test
    void theReceivingListLoadsEveryOrderTogether() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        lot(source, chain, 10, 50_000, null, "B");
        long first = createOrder(brake, 1);
        holdReceiving("nvlb", first);
        String token = signIn("nvlb");
        queries.reset();
        receivingList(token).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        long forOne = queries.prepared();

        long second = createOrder(brake, 1, chain, 1);
        long third = createOrder(chain, 2);
        holdReceiving("nvlb", second);
        holdReceiving("nvlb", third);
        queries.reset();
        receivingList(token).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].documentId", contains((int) first, (int) second,
                        (int) third)))
                .andExpect(jsonPath("$[*].partnerName", everyItem(
                        is("Cầu Giấy"))))
                .andExpect(jsonPath("$[*].lineCount", contains(1, 2, 1)));
        assertThat(queries.prepared()).isEqualTo(forOne);
    }

    private ResultActions receivingList(String token) throws Exception {
        return mvc.perform(get("/api/v1/warehouse-tasks/assigned-to-me").param("taskType", "TRANSFER_RECEIVING")
                .header(HttpHeaders.AUTHORIZATION, token));
    }

    // Lecturer feedback 12/11: the Staff member given the receiving records the arrival and then inspects it.
    @Test
    void theStaffGivenTheReceivingRecordsTheArrival() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 2);
        arriveAs("nvlb", order, arrivalNote())
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        assign("bmlb", "TRANSFER_RECEIVING", order, destStaff).andExpect(status().isOk());
        mvc.perform(get("/api/v1/warehouse-tasks/assigned-to-me").param("taskType", "TRANSFER_RECEIVING")
                        .header(HttpHeaders.AUTHORIZATION, signIn("nvlb")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].documentId").value(order));
        view("nvlb", "/" + order).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].productId").value(brake));

        Map<String, Object> future = arrivalNote();
        future.put("arrivedAt", java.time.LocalDateTime.now(clock).plusHours(1).toString());
        arriveAs("nvlb", order, future).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG138"));

        long staffId = userId("nvlb");
        String created = arriveAs("nvlb", order, arrivalNoteWithPhoto())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.deliveryDocumentNo").isEmpty())
                .andExpect(jsonPath("$.createdBy").value(staffId))
                .andExpect(jsonPath("$.recordedBy").isEmpty())
                .andExpect(jsonPath("$.recordedByName").isEmpty())
                .andExpect(jsonPath("$.confirmedByName").isEmpty())
                .andExpect(jsonPath("$.documents.length()").value(1))
                .andExpect(jsonPath("$.lines[0].documentQty").value(2))
                .andReturn().getResponse().getContentAsString();
        long receipt = ((Number) JsonPath.read(created, "$.id")).longValue();
        holdReceiving("bmlb", order);
        arriveAs("bmlb", order, arrivalNote()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG211"));
        assertThat(jdbc.queryForObject("SELECT status FROM warehouse_task WHERE task_type = 'TRANSFER_RECEIVING' "
                + "AND transfer_order_id = ? AND status = 'DONE'", String.class, order)).isEqualTo("DONE");
        assertThat(jdbc.queryForObject("SELECT assigned_to FROM warehouse_task WHERE task_type = 'INSPECTION' "
                + "AND goods_receipt_note_id = ? AND status = 'ASSIGNED'", Long.class, receipt)).isEqualTo(staffId);

        result("nvlb", order, receipt, brake, 2, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.recordedBy").value(staffId))
                .andExpect(jsonPath("$.recordedByName").value("Test nvlb"));
        confirm("bmlb", order, receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmedByName").value("Test bmlb"));
    }

    /** FR 9.3.1: the arrival time cannot be earlier than the dispatch time. */
    @Test
    void arrivalCannotBeBeforeDispatch() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 2);
        holdReceiving("bmlb", order);
        Map<String, Object> early = arrivalNote();
        early.put("arrivedAt", jdbc.queryForObject("SELECT dispatched_at FROM transfer_order WHERE id = ?",
                java.time.LocalDateTime.class, order).minusMinutes(1).toString());
        arriveAs("bmlb", order, early).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG370"))
                .andExpect(jsonPath("$.message")
                        .value("Thời điểm hàng đến không được trước thời điểm kho gửi xuất hàng."));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM goods_receipt_note WHERE receipt_type = ?", Long.class,
                "TRANSFER_IN")).isZero();
    }

    @Test
    void awaitingReceiptConfirmationFollowsStaffResultUntilTheManagerConfirms() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        long other = dispatchedOrder(brake, 5);

        long receipt = arrive("bmlb", order);
        assertThat(awaitingReceiptConfirmation(order)).isFalse();
        assign("bmlb", "INSPECTION", receipt, destStaff).andExpect(status().isOk());
        assertThat(awaitingReceiptConfirmation(order)).isFalse();
        result("nvlb", order, receipt, brake, 5, 0).andExpect(status().isOk());
        assertThat(awaitingReceiptConfirmation(order)).isTrue();
        assertThat(awaitingReceiptConfirmation(other)).isFalse();
        confirm("bmlb", order, receipt).andExpect(status().isOk());
        assertThat(awaitingReceiptConfirmation(order)).isFalse();
    }

    @Test
    void inspectorIsTheStaffHoldingTheInspectionUntilTheCountIsRecorded() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        UserAccount reader = createUser("nvlb2", Role.STAFF, dest);
        // Another destination Staff member may read the order: a finished receiving task on it.
        jdbc.update("INSERT INTO warehouse_task (task_type, transfer_order_id, store_id, assigned_to, assigned_by, "
                + "assigned_at, status) VALUES ('TRANSFER_RECEIVING', ?, ?, ?, ?, now(), 'DONE')", order, dest,
                reader.getId(), destManager.getId());

        long receipt = arrive("bmlb", order);
        // Arrival gives the inspection to the receiving Branch Manager until they assign it to Staff.
        assertThat(inspectorOf("nvlb2", order)).isEqualTo(userId("bmlb"));
        assign("bmlb", "INSPECTION", receipt, destStaff).andExpect(status().isOk());
        assertThat(inspectorOf("nvlb2", order)).isEqualTo(destStaff.getId());
        assertThat(inspectorOf("owner", order)).isEqualTo(destStaff.getId());

        result("nvlb", order, receipt, brake, 5, 0).andExpect(status().isOk());
        assertThat(inspectorOf("nvlb2", order)).isNull();
        confirm("bmlb", order, receipt).andExpect(status().isOk());
        assertThat(inspectorOf("owner", order)).isNull();
    }

    /** The inspector of the order's only receipt, as the user sees the order. */
    private Long inspectorOf(String username, long order) throws Exception {
        String body = view(username, "/" + order).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        Object inspector = JsonPath.read(body, "$.receipts[0].inspectorId");
        return inspector == null ? null : ((Number) inspector).longValue();
    }

    /** The flag on the list and on the detail of an order, which must agree. */
    private boolean awaitingReceiptConfirmation(long order) throws Exception {
        String list = view("owner", "").andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<Boolean> onList = JsonPath.read(list, "$.items[?(@.id == " + order + ")].awaitingReceiptConfirmation");
        assertThat(onList).hasSize(1);
        String detail = view("owner", "/" + order).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        boolean onDetail = JsonPath.read(detail, "$.awaitingReceiptConfirmation");
        assertThat(onList.get(0)).isEqualTo(onDetail);
        return onDetail;
    }
}
