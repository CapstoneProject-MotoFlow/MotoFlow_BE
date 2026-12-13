package fu.hl.g64.motorflow.sales;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SalesOrderApiTest extends SalesOrderTestData {

    @Test
    void branchManagerCreatesAnOrderWithPricesStockAndLotsToPickFirst() throws Exception {
        create(managerToken, order(null, customer, "RETAIL", null, lines(pad, 4, oil, 2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("AWAITING_PICKING"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.storeId").value(store))
                .andExpect(jsonPath("$.customerName").value("Anh Tuấn"))
                .andExpect(jsonPath("$.customerPhone").value("0912345678"))
                .andExpect(jsonPath("$.quantityBasis").value("REQUESTED"))
                .andExpect(jsonPath("$.referenceTotal").value(570_000))
                .andExpect(jsonPath("$.total").value(570_000))
                .andExpect(jsonPath("$.discountThreshold").value(10.0))
                .andExpect(jsonPath("$.lines[0].sku").value("MA-PHANH-01"))
                .andExpect(jsonPath("$.lines[0].referencePrice").value(100_000))
                .andExpect(jsonPath("$.lines[0].actualUnitPrice").value(100_000))
                .andExpect(jsonPath("$.lines[0].storageArea").value("Kệ A"))
                .andExpect(jsonPath("$.lines[0].binLocation").value("A-01"))
                // 2 of the 10 units expired on 01/10 and cannot be sold (BR-76).
                .andExpect(jsonPath("$.lines[0].sellableQty").value(8))
                .andExpect(jsonPath("$.lines[0].stockShortQty").value(0))
                // Earliest expiry first, then the lot without expiry (BR-75).
                .andExpect(jsonPath("$.lines[0].pickFirst", hasSize(2)))
                .andExpect(jsonPath("$.lines[0].pickFirst[0].lotId").value(padSoon))
                .andExpect(jsonPath("$.lines[0].pickFirst[0].takeQty").value(3))
                .andExpect(jsonPath("$.lines[0].pickFirst[1].lotId").value(padNoExpiry))
                .andExpect(jsonPath("$.lines[0].pickFirst[1].takeQty").value(1))
                .andExpect(jsonPath("$.lines[1].referencePrice").value(85_000))
                .andExpect(jsonPath("$.actions.canUpdate").value(true))
                .andExpect(jsonPath("$.actions.canAssignPicker").value(true))
                .andExpect(jsonPath("$.actions.canConfirm").value(false))
                .andExpect(jsonPath("$.history[0].action").value("CREATED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE entity_type = 'SALES_ORDER' "
                + "AND action = 'SALES_ORDER_CREATED'", Integer.class)).isEqualTo(1);
        // Holding is computed from the open orders, nothing is booked on the stock (BR-33).
        assertThat(jdbc.queryForObject("SELECT available_qty FROM stock_balance WHERE store_id = ? AND product_id = ?",
                Integer.class, store, pad)).isEqualTo(10);
        assertThat(notifications(manager, "SALES_ORDER_CREATED")).isZero();

        // A wholesale order below the threshold: 9.5% off, 95,000 and 76,925 (76,925.0 rounded half up).
        create(managerToken, order(store, null, "WHOLESALE", "9.5", lines(pad, 2, oil, 1)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.customerId").value(nullValue()))
                .andExpect(jsonPath("$.customerName").value(nullValue()))
                .andExpect(jsonPath("$.lines[0].actualUnitPrice").value(90_500))
                .andExpect(jsonPath("$.lines[1].actualUnitPrice").value(76_925))
                .andExpect(jsonPath("$.referenceTotal").value(285_000))
                .andExpect(jsonPath("$.total").value(257_925))
                .andExpect(jsonPath("$.discountAmount").value(27_075));

        // Missing stock does not stop the order (UC-53 step 5): GVHD 20/11, what cannot be sold now waits on a
        // waiting order. 8 sellable, 4 + 2 held by the two orders above: 2 sold now, 18 wait. Góp ý UI 21/11: only a
        // customer with a profile can wait; a walk-in customer is refused (MSG332).
        Map<String, Object> walkIn = order(null, null, "RETAIL", "0", lines(pad, 20));
        walkIn.put("walkInName", "  Chị Lan ");
        create(managerToken, walkIn).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG332"));
        String split = create(managerToken, order(null, customer, "RETAIL", "0", lines(pad, 20)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.customerName").value("Anh Tuấn"))
                .andExpect(jsonPath("$.status").value("AWAITING_PICKING"))
                .andExpect(jsonPath("$.lines[0].requestedQty").value(2))
                .andExpect(jsonPath("$.lines[0].heldByOthersQty").value(6))
                .andExpect(jsonPath("$.lines[0].stockShortQty").value(0))
                .andReturn().getResponse().getContentAsString();
        long waiting = ((Number) JsonPath.read(split, "$.split.waitingOrderId")).longValue();
        detail(managerToken, waiting)
                .andExpect(jsonPath("$.status").value("AWAITING_STOCK"))
                .andExpect(jsonPath("$.splitFromOrderId").value((Integer) JsonPath.read(split, "$.id")))
                .andExpect(jsonPath("$.lines[0].requestedQty").value(18))
                .andExpect(jsonPath("$.actions.canRelease").value(true))
                .andExpect(jsonPath("$.actions.canAssignPicker").value(false));

        // Owner chooses the store; its Branch Manager is asked to assign the picking, the Owner may too (GVHD 20/11).
        create(ownerToken, order(null, customer, "RETAIL", null, lines(pad, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG157"));
        // The pads are all held now; the last oil is not.
        create(ownerToken, order(store, customer, "RETAIL", null, lines(oil, 1)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("AWAITING_PICKING"))
                .andExpect(jsonPath("$.actions.canAssignPicker").value(true));
        assertThat(notifications(manager, "SALES_ORDER_CREATED")).isEqualTo(1);
    }

    @Test
    void createRefusesWrongLinesPricesAndScope() throws Exception {
        create(managerToken, order(null, customer, "RETAIL", null, lines(pad, 1, oil, 1, pad, 2)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG158"))
                .andExpect(jsonPath("$.message").value("Mỗi phụ tùng chỉ có một dòng trong đơn bán (dòng 3)."));
        create(managerToken, order(null, customer, "RETAIL", null, lines(999, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG57"));
        create(managerToken, order(null, customer, "RETAIL", null, lines(old, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG159"))
                .andExpect(jsonPath("$.message").value("Phụ tùng CU-01 đã ngừng kinh doanh, không thể đưa vào đơn bán."));
        create(managerToken, order(null, customer, "RETAIL", null, lines(pad, 1, lamp, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG160"))
                .andExpect(jsonPath("$.message").value("Phụ tùng DEN-01 chưa có giá bán lẻ đang áp dụng nên chưa bán được."));
        create(managerToken, order(null, customer, "RETAIL", "5", lines(pad, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG161"));
        // BR-16: the threshold itself is not "below" it.
        create(managerToken, order(null, customer, "WHOLESALE", "10", lines(pad, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG162"))
                .andExpect(jsonPath("$.message").value("Chiết khấu của đơn phải nhỏ hơn ngưỡng 10% đang áp dụng."));
        // 9.99% off 19 đ gives 17.10 đ, rounded to 17 đ: the invoice-wide rate 2/19 = 10.5% reaches the threshold (BR-15).
        price(lamp, 19, TODAY.atStartOfDay());
        create(managerToken, order(null, customer, "WHOLESALE", "9.99", lines(lamp, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG162"));
        create(managerToken, order(null, 999L, "RETAIL", null, lines(pad, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG74"));
        create(managerToken, order(otherStore, customer, "RETAIL", null, lines(pad, 1)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        create(staffToken, order(null, customer, "RETAIL", null, lines(pad, 1)))
                .andExpect(status().isForbidden());
        create(managerToken, order(null, customer, "RETAIL", null, lines(pad, 0)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG02"))
                .andExpect(jsonPath("$.fieldErrors['lines[0].quantity']").value("Số lượng phải lớn hơn 0."));
        create(managerToken, order(null, customer, "WHOLESALE", "5.123", lines(pad, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG02"));
        jdbc.update("UPDATE store SET status = 'INACTIVE' WHERE id = ?", otherStore);
        create(ownerToken, order(otherStore, customer, "RETAIL", null, lines(pad, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG46"));

        // Without a threshold in effect no discount is allowed; a retail order still is.
        jdbc.update("DELETE FROM pricing_policy WHERE policy_type = 'DISCOUNT_THRESHOLD'");
        clearCaches();
        create(managerToken, order(null, customer, "WHOLESALE", "5", lines(pad, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG163"));
        create(managerToken, order(null, customer, "WHOLESALE", "0", lines(pad, 1)))
                .andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sales_order", Integer.class)).isEqualTo(1);
    }

    @Test
    void previewShowsPricesStockAndThresholdWithoutSaving() throws Exception {
        mvc.perform(post("/api/v1/sales-orders/preview").header(HttpHeaders.AUTHORIZATION, managerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(order(null, null, "WHOLESALE", "5", lines(pad, 9, lamp, 1)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priced").value(false))
                .andExpect(jsonPath("$.withinThreshold").value(true))
                .andExpect(jsonPath("$.discountThreshold").value(10.0))
                .andExpect(jsonPath("$.referenceTotal").value(900_000))
                .andExpect(jsonPath("$.total").value(855_000))
                .andExpect(jsonPath("$.invoiceDiscountRate").value(5.0))
                .andExpect(jsonPath("$.lines[0].actualUnitPrice").value(95_000))
                .andExpect(jsonPath("$.lines[0].sellableQty").value(8))
                .andExpect(jsonPath("$.lines[0].shortQty").value(1))
                .andExpect(jsonPath("$.lines[1].retailPrice").value(nullValue()));
        mvc.perform(post("/api/v1/sales-orders/preview").header(HttpHeaders.AUTHORIZATION, managerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(order(null, null, "WHOLESALE", "12", lines(pad, 1)))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.withinThreshold").value(false));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sales_order", Integer.class)).isZero();
    }

    @Test
    void previewOfAnOrderBeingEditedKeepsItsOwnHoldSellable() throws Exception {
        // The order holds 3 of the 8 sellable pads; edited, it can still have all 8, as saving it allows.
        long order = createOrder(pad, 3);
        Map<String, Object> body = order(null, customer, "RETAIL", null, lines(pad, 8));
        preview(managerToken, null, body).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].sellableQty").value(5))
                .andExpect(jsonPath("$.lines[0].heldByOthersQty").value(3))
                .andExpect(jsonPath("$.lines[0].shortQty").value(3));
        preview(managerToken, order, body).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].sellableQty").value(8))
                .andExpect(jsonPath("$.lines[0].heldByOthersQty").value(0))
                .andExpect(jsonPath("$.lines[0].shortQty").value(0));
        // Another order's hold still counts.
        long other = createOrder(pad, 2);
        preview(managerToken, order, body).andExpect(jsonPath("$.lines[0].sellableQty").value(6))
                .andExpect(jsonPath("$.lines[0].heldByOthersQty").value(2));
        // Only the order's seller, and only while it is unfinished.
        preview(otherManagerToken, order, body).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        preview(managerToken, 999_999L, body).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MSG156"));
        jdbc.update("UPDATE sales_order SET status = 'CANCELLED', cancelled_by = created_by, cancelled_at = created_at, "
                + "cancellation_reason = 'Khách đổi ý' WHERE id = ?", other);
        preview(managerToken, other, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG164"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sales_order", Integer.class)).isEqualTo(2);
    }

    private org.springframework.test.web.servlet.ResultActions preview(String token, Long orderId,
                                                                      Map<String, Object> body) throws Exception {
        var request = post("/api/v1/sales-orders/preview").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content(json(body));
        return mvc.perform(orderId == null ? request : request.param("orderId", String.valueOf(orderId)));
    }

    @Test
    void assignedStaffPicksAndCorrectsWithoutPricesUntilConfirmation() throws Exception {
        long order = createOrder(pad, 4, oil, 2);
        assign(managerToken, "PICKING", order, staff).andExpect(status().isOk());

        list(staffToken).andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].total").value(nullValue()))
                .andExpect(jsonPath("$.items[0].customerPhone").value(nullValue()))
                .andExpect(jsonPath("$.items[0].nextAction").value("RECORD_PICKING"));
        list(otherStaffToken).andExpect(jsonPath("$.items", hasSize(0)));
        list(managerToken).andExpect(jsonPath("$.items[0].pickerName").value("Test staff"))
                .andExpect(jsonPath("$.items[0].nextAction").value(nullValue()));
        detail(staffToken, order).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(nullValue()))
                .andExpect(jsonPath("$.lines[0].referencePrice").value(nullValue()))
                .andExpect(jsonPath("$.lines[0].pickFirst[0].lotId").value(padSoon))
                .andExpect(jsonPath("$.history", hasSize(0)))
                .andExpect(jsonPath("$.actions.canRecordPicking").value(true));
        detail(otherStaffToken, order).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));

        pick(otherStaffToken, order, 1, pad, 4, null, oil, 2, null)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        pick(staffToken, order, 1, pad, 4, null)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG167"))
                .andExpect(jsonPath("$.message").value("Vui lòng ghi số lượng cho mọi phụ tùng của chứng từ, còn thiếu NHOT-01."));
        pick(staffToken, order, 1, pad, 4, null, lamp, 1, null, oil, 2, null)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG166"))
                .andExpect(jsonPath("$.message").value("Phụ tùng ở dòng 2 không có trong chứng từ hoặc đã có ở dòng trên."));
        pick(staffToken, order, 1, pad, 5, null, oil, 2, null)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG168"))
                .andExpect(jsonPath("$.message").value("Số đã lấy của phụ tùng MA-PHANH-01 không được lớn hơn số yêu cầu 4."));
        pick(staffToken, order, 2, pad, 4, null, oil, 2, null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG165"));

        pick(staffToken, order, 1, pad, 3, " Hộp bị móp ", oil, 2, "không dùng")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PICKED"))
                .andExpect(jsonPath("$.lines[0].pickedQty").value(3))
                .andExpect(jsonPath("$.lines[0].shortQty").value(1))
                .andExpect(jsonPath("$.lines[0].shortReason").value("Hộp bị móp"))
                // The note of a line picked in full is kept too.
                .andExpect(jsonPath("$.lines[1].shortQty").value(0))
                .andExpect(jsonPath("$.lines[1].shortReason").value("không dùng"))
                .andExpect(jsonPath("$.actions.canRecordPicking").value(true));
        assertThat(taskStatus("PICKING", order)).isEqualTo("RESULT_SUBMITTED");
        assertThat(notifications(manager, "SALES_ORDER_PICKED")).isEqualTo(1);
        // Picking moves no stock (UC-57).
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_movement WHERE movement_type = 'SALE_ISSUE'",
                Integer.class)).isZero();
        // The result is in: no reassignment (MSG39).
        assign(managerToken, "PICKING", order, otherStaff).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG39"));
        list(managerToken).andExpect(jsonPath("$.items[0].nextAction").value("CONFIRM"));

        // "Correct an unconfirmed result".
        pick(staffToken, order, 1, pad, 4, null, oil, 2, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].shortQty").value(0))
                .andExpect(jsonPath("$.lines[0].shortReason").value(nullValue()));
        assertThat(taskStatus("PICKING", order)).isEqualTo("RESULT_SUBMITTED");

        confirm(managerToken, order, 1, pad, 4, oil, 2).andExpect(status().isOk());
        pick(staffToken, order, 1, pad, 4, null, oil, 2, null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG29"));
    }

    @Test
    void confirmingShortDeliverySavesARepricedVersion() throws Exception {
        long order = createOrder(pad, 4, oil, 2);
        assign(managerToken, "PICKING", order, staff);
        confirm(managerToken, order, 1, pad, 4, oil, 2)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG174"));
        pick(staffToken, order, 1, pad, 3, "Thiếu hàng", oil, 2, null).andExpect(status().isOk());

        confirm(managerToken, order, 1, pad, 4, oil, 2)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG169"))
                .andExpect(jsonPath("$.message").value("Số giao của phụ tùng MA-PHANH-01 không được lớn hơn số đã lấy 3."));
        confirm(managerToken, order, 1, pad, 0, oil, 0)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG170"));
        confirm(managerToken, order, 2, pad, 3, oil, 2)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG165"));
        mvc.perform(post("/api/v1/sales-orders/" + order + "/confirm").header(HttpHeaders.AUTHORIZATION, managerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("version", 1,
                                "customerAgreed", false, "lines", List.of(Map.of("productId", pad, "deliveredQty", 3))))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG02"))
                .andExpect(jsonPath("$.fieldErrors.customerAgreed").value("Vui lòng xác nhận khách hàng đồng ý nhận hàng."));
        confirm(staffToken, order, 1, pad, 3, oil, 2).andExpect(status().isForbidden());
        confirm(otherManagerToken, order, 1, pad, 3, oil, 2)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));

        // The oil price changed after the order was saved: the new version takes it (BR-18, BR-36).
        price(oil, 90_000, TODAY.atStartOfDay());
        confirm(managerToken, order, 1, pad, 3, oil, 2)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.quantityBasis").value("DELIVERED"))
                .andExpect(jsonPath("$.lines[0].deliveredQty").value(3))
                .andExpect(jsonPath("$.lines[0].requestedQty").value(4))
                .andExpect(jsonPath("$.lines[1].actualUnitPrice").value(90_000))
                .andExpect(jsonPath("$.total").value(480_000))
                .andExpect(jsonPath("$.confirmedBy").value("Test bm"))
                .andExpect(jsonPath("$.history[0].action").value("CONFIRMED"))
                .andExpect(jsonPath("$.history[0].version").value(2))
                .andExpect(jsonPath("$.history[1].action").value("VERSIONED"))
                .andExpect(jsonPath("$.history[1].cause").value("DELIVERY"));
        assertThat(taskStatus("PICKING", order)).isEqualTo("DONE");
        // Confirmation moves no stock and creates no receivable (BR-38).
        assertThat(jdbc.queryForObject("SELECT available_qty FROM stock_balance WHERE store_id = ? AND product_id = ?",
                Integer.class, store, pad)).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM receivable", Integer.class)).isZero();

        mvc.perform(get("/api/v1/sales-orders/" + order + "/versions").header(HttpHeaders.AUTHORIZATION, managerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].cause").value("CREATED"))
                .andExpect(jsonPath("$[0].lines[1].referencePrice").value(85_000))
                .andExpect(jsonPath("$[0].total").value(570_000))
                .andExpect(jsonPath("$[1].cause").value("DELIVERY"))
                .andExpect(jsonPath("$[1].lines[0].deliveredQty").value(3))
                .andExpect(jsonPath("$[1].total").value(480_000));
        mvc.perform(get("/api/v1/sales-orders/" + order + "/versions").header(HttpHeaders.AUTHORIZATION, staffToken))
                .andExpect(status().isForbidden());

        // The same delivery again changes nothing; another delivery is a new version.
        confirm(managerToken, order, 2, pad, 3, oil, 2).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2));
        confirm(managerToken, order, 2, pad, 2, oil, 2).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(3))
                .andExpect(jsonPath("$.total").value(380_000));
        list(managerToken).andExpect(jsonPath("$.items[0].version").value(3))
                .andExpect(jsonPath("$.items[0].total").value(380_000))
                .andExpect(jsonPath("$.items[0].nextAction").value("COLLECT_PAYMENT"));
    }

    @Test
    void noteIsSavedAndChangingOnlyItKeepsTheVersionAndConfirmation() throws Exception {
        Map<String, Object> body = order(null, customer, "RETAIL", null, lines(pad, 4, oil, 2));
        body.put("note", "  Khách lấy chiều nay  ");
        String created = create(managerToken, body).andExpect(status().isCreated())
                .andExpect(jsonPath("$.note").value("Khách lấy chiều nay"))
                .andReturn().getResponse().getContentAsString();
        long order = ((Number) JsonPath.read(created, "$.id")).longValue();
        assign(managerToken, "PICKING", order, staff);
        // The picker reads the note too.
        detail(staffToken, order).andExpect(jsonPath("$.note").value("Khách lấy chiều nay"));
        pick(staffToken, order, 1, pad, 4, null, oil, 2, null);
        confirm(managerToken, order, 1, pad, 4, oil, 2).andExpect(jsonPath("$.status").value("CONFIRMED"));

        // A new note only: same version, still confirmed (BR-36 does not apply to the memo).
        body.put("note", "Giao cho anh Nam");
        update(managerToken, order, 1, body).andExpect(status().isOk())
                .andExpect(jsonPath("$.note").value("Giao cho anh Nam"))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
        // Blank clears it.
        body.put("note", " ");
        update(managerToken, order, 1, body).andExpect(status().isOk())
                .andExpect(jsonPath("$.note").value(nullValue()))
                .andExpect(jsonPath("$.version").value(1));
        body.put("note", "x".repeat(501));
        update(managerToken, order, 1, body).andExpect(status().isBadRequest());
    }

    @Test
    void updatingSavesVersionsAndSendsChangedLinesBackToThePicker() throws Exception {
        long order = createOrder(pad, 4, oil, 2);
        assign(managerToken, "PICKING", order, staff);
        pick(staffToken, order, 1, pad, 4, null, oil, 2, null);
        confirm(managerToken, order, 1, pad, 4, oil, 2).andExpect(jsonPath("$.status").value("CONFIRMED"));

        // Nothing changed: no version.
        update(managerToken, order, 1, order(null, customer, "RETAIL", null, lines(pad, 4, oil, 2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        // A discount only: picking still holds, confirmation does not (BR-36).
        update(managerToken, order, 1, order(null, customer, "WHOLESALE", "5", lines(pad, 4, oil, 2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.status").value("PICKED"))
                .andExpect(jsonPath("$.confirmedAt").value(nullValue()))
                .andExpect(jsonPath("$.lines[0].pickedQty").value(4))
                .andExpect(jsonPath("$.lines[0].deliveredQty").value(nullValue()))
                .andExpect(jsonPath("$.lines[0].actualUnitPrice").value(95_000))
                .andExpect(jsonPath("$.history[0].cause").value("UPDATE"));
        update(managerToken, order, 1, order(null, customer, "RETAIL", null, lines(pad, 4)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG165"))
                .andExpect(jsonPath("$.message").value("Đơn bán vừa được lưu sang phiên bản 2. Vui lòng tải lại đơn rồi thực hiện lại."));
        update(managerToken, order, 2, order(null, customer, "WHOLESALE", "5", lines(pad, 4, oil, 2, old, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG159"));
        confirm(managerToken, order, 2, pad, 4, oil, 2).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED")).andExpect(jsonPath("$.version").value(2));

        // More oil: the goods must be picked again by the same Staff member.
        update(managerToken, order, 2, order(null, customer, "WHOLESALE", "5", lines(pad, 4, oil, 3)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(3))
                .andExpect(jsonPath("$.status").value("AWAITING_PICKING"))
                .andExpect(jsonPath("$.lines[0].pickedQty").value(4))
                .andExpect(jsonPath("$.lines[1].pickedQty").value(nullValue()))
                .andExpect(jsonPath("$.picker.name").value("Test staff"))
                .andExpect(jsonPath("$.picker.taskStatus").value("ASSIGNED"));
        assertThat(notifications(staff, "SALES_ORDER_CHANGED")).isEqualTo(1);
        pick(staffToken, order, 2, pad, 4, null, oil, 3, null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG165"));
        // A walk-in name only after that: version 4 asks for the same goods, so a result for version 3 still counts.
        Map<String, Object> walkIn = order(null, null, "WHOLESALE", "5", lines(pad, 4, oil, 3));
        walkIn.put("walkInName", "Khách quen");
        update(managerToken, order, 3, walkIn).andExpect(jsonPath("$.version").value(4))
                .andExpect(jsonPath("$.customerName").value("Khách quen"));
        pick(staffToken, order, 3, pad, 4, null, oil, 3, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PICKED"));

        // A removed line goes; the removed and kept parts keep their line numbers.
        update(managerToken, order, 4, order(null, customer, "RETAIL", null, lines(oil, 3, pad, 1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines", hasSize(2)))
                .andExpect(jsonPath("$.lines[0].lineNo").value(1))
                .andExpect(jsonPath("$.lines[0].requestedQty").value(1))
                .andExpect(jsonPath("$.status").value("AWAITING_PICKING"));
        update(managerToken, order, 5, order(null, customer, "RETAIL", null, lines(oil, 3)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines", hasSize(1)))
                .andExpect(jsonPath("$.lines[0].sku").value("NHOT-01"));
        update(managerToken, order, 6, order(null, customer, "RETAIL", null, lines(oil, 3, pad, 2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[1].lineNo").value(3));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = 'SALES_ORDER_VERSIONED' "
                + "AND entity_id = ?", Integer.class, order)).isEqualTo(6);

        update(otherManagerToken, order, 7, order(null, customer, "RETAIL", null, lines(oil, 1)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        mvc.perform(get("/api/v1/sales-orders/" + order + "/versions").header(HttpHeaders.AUTHORIZATION,
                otherManagerToken)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        jdbc.update("UPDATE sales_order SET status = 'CANCELLED', cancellation_reason = 'x' WHERE id = ?", order);
        update(managerToken, order, 7, order(null, customer, "RETAIL", null, lines(oil, 1)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG164"));
        // Another store learns nothing of the order's state: refused before the state is checked.
        update(otherManagerToken, order, 7, order(null, customer, "RETAIL", null, lines(oil, 1)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        confirm(otherManagerToken, order, 7, oil, 3)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        pick(otherStaffToken, order, 7, oil, 3, null)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        pick(staffToken, order, 7, oil, 3, null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG164"));
    }

    @Test
    void aBranchManagerSellingAloneConfirmsWhatTheyPicked() throws Exception {
        // K1 (PM 19/11): a Branch Manager selling alone picks the goods themself and may confirm; the Owner is told.
        long order = createOrder(pad, 1);
        assign(managerToken, "PICKING", order, manager).andExpect(status().isOk());
        pick(managerToken, order, 1, pad, 1, null).andExpect(status().isOk());
        detail(managerToken, order).andExpect(jsonPath("$.actions.canConfirm").value(true));
        list(managerToken).andExpect(jsonPath("$.items[0].nextAction").value("CONFIRM"));
        confirm(managerToken, order, 1, pad, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification WHERE notification_type = "
                + "'TASK_SELF_CONFIRMED' AND ref_id = ?", Long.class, order)).isEqualTo(1);
    }

    @Test
    void theOwnerGivesOrTakesThePickingLikeABranchManager() throws Exception {
        // GVHD 20/11: the Owner sells like a Branch Manager, so they also give the picking or pick themself.
        long given = createOrder(pad, 1);
        detail(ownerToken, given).andExpect(jsonPath("$.actions.canAssignPicker").value(true));
        assign(ownerToken, "PICKING", given, staff).andExpect(status().isOk());
        pick(staffToken, given, 1, pad, 1, null).andExpect(status().isOk());

        long order = createOrder(pad, 1);
        assign(ownerToken, "PICKING", order, owner).andExpect(status().isOk());
        detail(ownerToken, order).andExpect(jsonPath("$.actions.canRecordPicking").value(true));
        pick(ownerToken, order, 1, pad, 1, null).andExpect(status().isOk());
        detail(ownerToken, order).andExpect(jsonPath("$.actions.canConfirm").value(true));
        confirm(ownerToken, order, 1, pad, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
        // Nobody above the Owner to tell.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification WHERE notification_type = "
                + "'TASK_SELF_CONFIRMED' AND ref_id = ?", Long.class, order)).isZero();
    }

    @Test
    void creationAndConfirmationCheckMarginAndStock() throws Exception {
        // The Owner may confirm what the Branch Manager picked.
        long order = createOrder(pad, 4);
        assign(managerToken, "PICKING", order, manager).andExpect(status().isOk());
        pick(managerToken, order, 1, pad, 4, null).andExpect(status().isOk());
        detail(ownerToken, order).andExpect(jsonPath("$.actions.canConfirm").value(true));

        // Only 3 sellable units left: the lot without expiry was used elsewhere.
        jdbc.update("UPDATE lot_balance SET quantity = 0 WHERE lot_id = ?", padNoExpiry);
        confirm(ownerToken, order, 1, pad, 4)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG171"))
                .andExpect(jsonPath("$.message").value("Không đủ hàng còn hạn tại cửa hàng để giao: MA-PHANH-01 cần 4, còn 3."));
        jdbc.update("UPDATE lot_balance SET quantity = 5 WHERE lot_id = ?", padNoExpiry);

        // BR-88 at 60%: 4 × 60,000 × 1.6 = 384,000; at 5% off the order makes 380,000.
        jdbc.update("UPDATE pricing_policy SET rate = 60 WHERE policy_type = 'MINIMUM_MARGIN'");
        clearCaches();
        create(ownerToken, order(store, customer, "WHOLESALE", "5", lines(pad, 4)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG173"))
                .andExpect(jsonPath("$.message").value("Tổng tiền của đơn phải từ 384.000 đ trở lên theo biên lợi nhuận tối thiểu 60%."));
        create(managerToken, order(null, customer, "WHOLESALE", "5", lines(pad, 4)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG172"));
        // BR-88 at confirmation (UC-58 step 6): at 80% the minimum is 4 × 60,000 × 1.8 = 432,000 > 400,000 picked.
        jdbc.update("UPDATE pricing_policy SET rate = 80 WHERE policy_type = 'MINIMUM_MARGIN'");
        clearCaches();
        confirm(ownerToken, order, 1, pad, 4)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG173"))
                .andExpect(jsonPath("$.message").value("Tổng tiền của đơn phải từ 432.000 đ trở lên theo biên lợi nhuận tối thiểu 80%."));
        assertThat(jdbc.queryForObject("SELECT status FROM sales_order WHERE id = ?", String.class, order))
                .isEqualTo("PICKED");
        jdbc.update("UPDATE pricing_policy SET rate = 5 WHERE policy_type = 'MINIMUM_MARGIN'");
        clearCaches();
        confirm(ownerToken, order, 1, pad, 4).andExpect(status().isOk())
                .andExpect(jsonPath("$.confirmedBy").value("Test owner"));
    }

    /** Order of 4 pads (400,000 at 100,000 each), picked, while the average cost is 60,000 and the margin 5%. */
    private long pickedBeforeCostRose() throws Exception {
        long order = createOrder(pad, 4);
        assign(managerToken, "PICKING", order, staff).andExpect(status().isOk());
        pick(staffToken, order, 1, pad, 4, null).andExpect(status().isOk());
        // A later receipt raises the moving average cost of the pad to 150,000: 4 × 150,000 × 1.05 = 630,000.
        jdbc.update("UPDATE product SET moving_avg_cost = 150000 WHERE id = ?", pad);
        clearCaches();
        return order;
    }

    @Test
    void confirmationRefusesAnOrderBelowCostAfterTheCostRose() throws Exception {
        long order = pickedBeforeCostRose();

        // Control: a new order for the same part is already blocked by BR-88.
        create(managerToken, order(null, customer, "RETAIL", null, lines(pad, 1)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG172"));

        // The picked order is not confirmed: same version, still PICKED, nothing sold.
        confirm(managerToken, order, 1, pad, 4)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG172"));
        assertThat(jdbc.queryForObject("SELECT status FROM sales_order WHERE id = ?", String.class, order))
                .isEqualTo("PICKED");
        detail(managerToken, order).andExpect(jsonPath("$.status").value("PICKED"))
                .andExpect(jsonPath("$.version").value(1));
    }

    @Test
    void confirmationOfAnOwnerOrderBelowCostTellsTheOwnerTheMinimumAmount() throws Exception {
        long order = pickedBeforeCostRose();

        confirm(ownerToken, order, 1, pad, 4)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG173"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("630.000 đ")))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("5%")));
        assertThat(jdbc.queryForObject("SELECT status FROM sales_order WHERE id = ?", String.class, order))
                .isEqualTo("PICKED");
    }

    @Test
    void lowerRetailPriceThenShortDeliveryIsCheckedAgainstCost() throws Exception {
        long order = createOrder(pad, 4);
        assign(managerToken, "PICKING", order, staff).andExpect(status().isOk());
        pick(staffToken, order, 1, pad, 4, null).andExpect(status().isOk());

        // The Owner lowers the retail price of the pad to 50,000, below its cost of 60,000, after the order was opened.
        LocalDateTime now = LocalDateTime.now(clock);
        price(pad, 50_000, now.minusMinutes(1));
        clearCaches();

        // Delivering 3 of 4 makes a new version at 50,000: 150,000 < 3 × 60,000 × 1.05 = 189,000.
        confirm(managerToken, order, 1, pad, 3)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG172"));
        assertThat(jdbc.queryForObject("SELECT status FROM sales_order WHERE id = ?", String.class, order))
                .isEqualTo("PICKED");
    }

    @Test
    void listFiltersByStoreTabSearchAndScope() throws Exception {
        long first = createOrder(pad, 1);
        Map<String, Object> walkIn = order(null, null, "RETAIL", null, lines(oil, 1));
        walkIn.put("walkInName", "Chị Lan");
        // Review 13/12 (R-01): the walk-in phone follows the phone rule of the profiles.
        walkIn.put("walkInPhone", "++++++++");
        create(managerToken, walkIn).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.walkInPhone").value("Số điện thoại gồm 8–20 chữ số."));
        walkIn.put("walkInPhone", "0987000111");
        long second = ((Number) JsonPath.read(create(managerToken, walkIn).andReturn().getResponse()
                .getContentAsString(), "$.id")).longValue();
        long elsewhere = ((Number) JsonPath.read(create(ownerToken, order(otherStore, customer, "RETAIL", null,
                lines(oil, 1))).andReturn().getResponse().getContentAsString(), "$.id")).longValue();

        list(managerToken).andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[0].id").value(second))
                .andExpect(jsonPath("$.items[0].customerName").value("Chị Lan"))
                .andExpect(jsonPath("$.items[1].nextAction").value("ASSIGN_PICKER"))
                .andExpect(jsonPath("$.items[1].total").value(100_000));
        list(managerToken, "storeId", String.valueOf(otherStore))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        list(ownerToken).andExpect(jsonPath("$.totalItems").value(3));
        list(ownerToken, "storeId", String.valueOf(otherStore)).andExpect(jsonPath("$.items[0].id").value(elsewhere))
                .andExpect(jsonPath("$.items[0].storeName").value("Long Biên"));
        list(managerToken, "q", "0987").andExpect(jsonPath("$.items", hasSize(1)));
        list(managerToken, "q", "tuấn").andExpect(jsonPath("$.items[0].id").value(first));
        list(managerToken, "q", "TUAN").andExpect(jsonPath("$.items[0].id").value(first));
        list(managerToken, "q", "#" + first).andExpect(jsonPath("$.items[0].id").value(first));

        jdbc.update("UPDATE sales_order SET status = 'CANCELLED', cancellation_reason = 'x', created_at = ? WHERE id = ?",
                TODAY.minusDays(3).atTime(9, 0), first);
        list(managerToken).andExpect(jsonPath("$.totalItems").value(1));
        // Other tabs: today by default, or the chosen days.
        list(managerToken, "view", "CANCELLED").andExpect(jsonPath("$.totalItems").value(0));
        list(managerToken, "view", "CANCELLED", "createdFrom", TODAY.minusDays(5).toString())
                .andExpect(jsonPath("$.totalItems").value(1));
        list(managerToken, "view", "ALL", "createdFrom", TODAY.minusDays(5).toString())
                .andExpect(jsonPath("$.totalItems").value(2));

        detail(otherManagerToken, second).andExpect(status().isForbidden());
        detail(ownerToken, elsewhere).andExpect(status().isOk());
        detail(managerToken, 999).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG156"));
    }

    @Test
    void listFiltersByStatusInsideTheTab() throws Exception {
        long waiting = createOrder(pad, 1);
        long notAssigned = createOrder(pad, 1);
        long picked = createOrder(pad, 1);
        long completed = createOrder(oil, 1);
        long cancelled = createOrder(oil, 1);
        jdbc.update("UPDATE sales_order SET created_at = ? WHERE id = ?", TODAY.minusDays(3).atTime(9, 0), waiting);
        jdbc.update("UPDATE sales_order SET status = 'PICKED' WHERE id = ?", picked);
        jdbc.update("UPDATE sales_order SET status = 'COMPLETED', completion_type = 'PAID', created_at = ? WHERE id = ?",
                TODAY.minusDays(3).atTime(10, 0), completed);
        jdbc.update("UPDATE sales_order SET status = 'CANCELLED', cancellation_reason = 'x' WHERE id = ?", cancelled);

        // An unfinished status shows every day, like the OPEN tab, with or without a tab.
        list(managerToken, "status", "AWAITING_PICKING").andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[0].id").value(notAssigned))
                .andExpect(jsonPath("$.items[1].id").value(waiting));
        list(managerToken, "view", "OPEN", "status", "PICKED")
                .andExpect(jsonPath("$.totalItems").value(1)).andExpect(jsonPath("$.items[0].id").value(picked));
        list(managerToken, "view", "ALL", "status", "AWAITING_PICKING").andExpect(jsonPath("$.totalItems").value(2));
        // A finished status keeps the chosen creation days, today by default.
        list(managerToken, "status", "COMPLETED").andExpect(jsonPath("$.totalItems").value(0));
        list(managerToken, "status", "COMPLETED", "createdFrom", TODAY.minusDays(5).toString())
                .andExpect(jsonPath("$.totalItems").value(1)).andExpect(jsonPath("$.items[0].id").value(completed));
        list(managerToken, "view", "CANCELLED", "status", "CANCELLED")
                .andExpect(jsonPath("$.totalItems").value(1)).andExpect(jsonPath("$.items[0].id").value(cancelled));
        // A status outside the tab finds nothing; an unknown status is refused.
        list(managerToken, "view", "OPEN", "status", "COMPLETED", "page", "0", "size", "5")
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(0))
                .andExpect(jsonPath("$.items", hasSize(0))).andExpect(jsonPath("$.size").value(5));
        list(managerToken, "status", "DONE").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG02")).andExpect(jsonPath("$.fieldErrors.status").exists());

        // Staff: still only the orders they are picking.
        assign(managerToken, "PICKING", waiting, staff).andExpect(status().isOk());
        list(staffToken, "status", "AWAITING_PICKING").andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].id").value(waiting));
        list(staffToken, "status", "PICKED").andExpect(jsonPath("$.totalItems").value(0));
    }

    @Test
    void searchFindsAnOrderByTheCodeTheScreenShowsAndFallsBackToTheCustomer() throws Exception {
        long first = createOrder(pad, 1);
        Map<String, Object> walkIn = order(null, null, "RETAIL", null, lines(oil, 1));
        walkIn.put("walkInName", "SOX Shop");
        long shop = ((Number) JsonPath.read(create(managerToken, walkIn).andReturn().getResponse()
                .getContentAsString(), "$.id")).longValue();

        for (String code : List.of("SO-" + first, "so-" + first, "SO " + first, "SO" + first, "#" + first,
                String.valueOf(first))) {
            list(managerToken, "q", code).andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalItems").value(1))
                    .andExpect(jsonPath("$.items[0].id").value(first));
        }
        // Not an order code: searched by customer name, as before.
        list(managerToken, "q", "SOX").andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].id").value(shop));
        list(managerToken, "q", "SO-").andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(0));
    }

    /** HKD item 2a: the VAT fixed at completion. E-invoice export (PM 08/12): who may export the order. */
    @Test
    void theDetailShowsTheVatAndWhoMayExportTheEInvoice() throws Exception {
        long open = createOrder(oil, 1);
        assign(managerToken, "PICKING", open, staff).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT vat_rate FROM sales_order WHERE id = ?", BigDecimal.class, open))
                .isNull();
        assertThat(jdbc.queryForObject("SELECT vat_amount FROM sales_order WHERE id = ?", Long.class, open)).isNull();
        detail(managerToken, open).andExpect(jsonPath("$.tax").doesNotExist())
                .andExpect(jsonPath("$.einvoice").value(nullValue()))
                .andExpect(jsonPath("$.actions.canExportEInvoice").value(false));
        // The picker sees no money.
        detail(staffToken, open).andExpect(status().isOk()).andExpect(jsonPath("$.tax").doesNotExist())
                .andExpect(jsonPath("$.einvoice").value(nullValue()))
                .andExpect(jsonPath("$.actions.canExportEInvoice").value(false));

        long sale = completedOrder(pad, 2);   // 200,000 đ at the default 1%
        assertThat(jdbc.queryForObject("SELECT vat_rate FROM sales_order WHERE id = ?", BigDecimal.class, sale))
                .isEqualByComparingTo("1");
        assertThat(jdbc.queryForObject("SELECT vat_amount FROM sales_order WHERE id = ?", Long.class, sale))
                .isEqualTo(2_000L);
        detail(managerToken, sale).andExpect(jsonPath("$.tax").doesNotExist())
                .andExpect(jsonPath("$.einvoice.exported").value(false))
                .andExpect(jsonPath("$.einvoice.buyerType").value(nullValue()))
                .andExpect(jsonPath("$.einvoice.exportCount").value(0))
                .andExpect(jsonPath("$.einvoice.openCorrection").value(false))
                .andExpect(jsonPath("$.einvoice.correctedAfterExport").value(false))
                .andExpect(jsonPath("$.actions.canExportEInvoice").value(true));
        detail(ownerToken, sale).andExpect(jsonPath("$.actions.canExportEInvoice").value(true));
        detail(otherManagerToken, sale).andExpect(status().isForbidden());
    }
}
