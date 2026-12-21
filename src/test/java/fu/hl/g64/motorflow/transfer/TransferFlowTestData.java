package fu.hl.g64.motorflow.transfer;

import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.inventory.dto.NewLotPosting;
import fu.hl.g64.motorflow.inventory.entity.StockMovement.SourceRef;
import fu.hl.g64.motorflow.inventory.entity.enums.LotSourceType;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.inventory.service.InventoryPostingService;
import fu.hl.g64.motorflow.support.ApiTestUsers;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A transfer from the Cầu Giấy warehouse to Long Biên, coordinated by the central warehouse Branch Manager, with real
 * lots at the source. Steps of the flow go through the API so each test starts from what the previous step posted.
 */
public abstract class TransferFlowTestData extends ApiTestUsers {

    protected static final String ORDERS = "/api/v1/transfer-orders";

    @Autowired
    protected InventoryPostingService posting;
    @Autowired
    protected TransactionTemplate tx;

    protected UserAccount owner;
    protected UserAccount sourceManager;
    protected UserAccount otherSourceManager;
    protected UserAccount destManager;
    protected UserAccount sourceStaff;
    protected UserAccount destStaff;
    protected long central;
    protected long source;
    protected long dest;
    protected long brake;
    protected long chain;
    protected LocalDate today;
    private long supplier;
    private long purchaseOrder;

    @BeforeEach
    protected void setUpStoresAndParts() {
        resetDatabaseAndClock();
        today = LocalDate.now(clock);
        central = createStore("Kho tổng");
        jdbc.update("UPDATE store SET is_central = TRUE WHERE id = ?", central);
        source = createStore("Cầu Giấy");
        dest = createStore("Long Biên");
        owner = createUser("owner", Role.OWNER, null);
        createUser("bmkt", Role.BRANCH_MANAGER, central);
        sourceManager = createUser("bmcg", Role.BRANCH_MANAGER, source);
        otherSourceManager = createUser("bmcg2", Role.BRANCH_MANAGER, source);
        destManager = createUser("bmlb", Role.BRANCH_MANAGER, dest);
        sourceStaff = createUser("nvcg", Role.STAFF, source);
        destStaff = createUser("nvlb", Role.STAFF, dest);
        long category = jdbc.queryForObject("INSERT INTO part_category (category_name, vehicle_type) "
                + "VALUES ('Phanh', 'MOTORCYCLE') RETURNING id", Long.class);
        brake = product("MA-PHANH", "Má phanh trước", category);
        chain = product("XICH-XE", "Xích tải", category);
        supplier = jdbc.queryForObject("INSERT INTO supplier (supplier_name) VALUES ('Honda') "
                + "RETURNING id", Long.class);
        purchaseOrder = jdbc.queryForObject("INSERT INTO purchase_order (supplier_id, store_id, created_by) "
                + "VALUES (?, ?, ?) RETURNING id", Long.class, supplier, source, owner.getId());
    }

    /** A supplier lot of {@code quantity} available units at {@code store}. */
    protected long lot(long store, long product, int quantity, long unitPrice, LocalDate expiry, String lotNo) {
        long receipt = jdbc.queryForObject("INSERT INTO goods_receipt_note (receipt_type, purchase_order_id, "
                + "delivery_document_no, arrived_at) VALUES ('SUPPLIER_DELIVERY', ?, ?, now()) RETURNING id", Long.class,
                purchaseOrder, "PX-" + System.nanoTime());
        long line = jdbc.queryForObject("INSERT INTO goods_receipt_note_line (goods_receipt_note_id, product_id, "
                + "document_qty, delivered_qty, passed_qty) VALUES (?, ?, ?, ?, ?) RETURNING id", Long.class, receipt,
                product, quantity, quantity, quantity);
        return tx.execute(s -> posting.receiveNewLot(new NewLotPosting(store, product, LotSourceType.RECEIPT, line,
                supplier, today.minusDays(30), unitPrice, lotNo, null, expiry, Map.of(StockStatus.AVAILABLE, quantity),
                MovementType.RECEIPT_CONFIRMED, SourceRef.goodsReceiptNote(receipt), owner.getId(), null))).getId();
    }

    /** UC-71 by the central warehouse Branch Manager: [productId, plannedQty, ...]. */
    protected long createOrder(long... lines) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < lines.length; i += 2) {
            rows.add(Map.of("productId", lines[i], "plannedQty", lines[i + 1]));
        }
        mvc.perform(post(ORDERS).header(HttpHeaders.AUTHORIZATION, signIn("bmkt"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("sourceStoreId", source, "destStoreId", dest, "lines", rows))))
                .andExpect(status().isCreated());
        return jdbc.queryForObject("SELECT max(id) FROM transfer_order", Long.class);
    }

    protected ResultActions assign(String manager, String type, long document, UserAccount assignee) throws Exception {
        return mvc.perform(post("/api/v1/warehouse-tasks").header(HttpHeaders.AUTHORIZATION, signIn(manager))
                .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("taskType", type, "documentId", document,
                        "assigneeId", assignee.getId()))));
    }

    /** UC-57: [productId, preparedQty, ...]; a short line gets a reason (FR 9.2.2). */
    protected ResultActions prepare(String preparer, long order, long... lines) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < lines.length; i += 2) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("productId", lines[i]);
            row.put("preparedQty", lines[i + 1]);
            Integer planned = jdbc.queryForObject("SELECT planned_qty FROM transfer_order_line WHERE "
                    + "transfer_order_id = ? AND product_id = ?", Integer.class, order, lines[i]);
            if (planned != null && lines[i + 1] < planned) {
                row.put("shortReason", "Thiếu hàng (fixture).");
            }
            rows.add(row);
        }
        return mvc.perform(put(ORDERS + "/" + order + "/prepared-lines").header(HttpHeaders.AUTHORIZATION,
                signIn(preparer)).contentType(MediaType.APPLICATION_JSON).content(json(Map.of("lines", rows))));
    }

    /** UC-74: [productId, dispatchedQty, ...]. */
    protected ResultActions dispatch(String manager, long order, long... lines) throws Exception {
        return dispatch(manager, order, Map.of(), lines);
    }

    protected ResultActions dispatch(String manager, long order, Map<String, Object> handover, long... lines)
            throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < lines.length; i += 2) {
            rows.add(Map.of("productId", lines[i], "dispatchedQty", lines[i + 1]));
        }
        Map<String, Object> body = new LinkedHashMap<>(handover);
        body.put("lines", rows);
        return mvc.perform(post(ORDERS + "/" + order + "/dispatch").header(HttpHeaders.AUTHORIZATION, signIn(manager))
                .contentType(MediaType.APPLICATION_JSON).content(json(body)));
    }

    protected static Map<String, Object> uploaded(String fileName) {
        return Map.of("storageKey", "motoflow/attachments/" + UUID.randomUUID(), "fileName", fileName,
                "contentType", "image/jpeg", "fileSize", 100_000);
    }

    /** Created, prepared by source Staff and dispatched by the source Branch Manager: [productId, quantity, ...]. */
    protected long dispatchedOrder(long... lines) throws Exception {
        long order = createOrder(lines);
        assign("bmcg", "DISPATCH_PREPARATION", order, sourceStaff).andExpect(status().isOk());
        prepare("nvcg", order, lines).andExpect(status().isOk());
        dispatch("bmcg", order, lines).andExpect(status().isOk());
        return order;
    }

    /** Optional arrival time and photos when transfer goods reach the destination (E02). */
    protected Map<String, Object> arrivalNote() {
        return new java.util.LinkedHashMap<>();
    }

    protected Map<String, Object> arrivalNoteWithPhoto() {
        Map<String, Object> body = arrivalNote();
        body.put("photos", List.of(Map.of("storageKey", "motoflow/attachments/" + java.util.UUID.randomUUID(),
                "fileName", "hang-chuyen.jpg", "contentType", "image/jpeg", "fileSize", 100_000)));
        return body;
    }

    /** UC-106 as is: the caller must already hold the transfer's receiving task. */
    protected ResultActions arriveAs(String username, long order, Map<String, Object> body) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/receipts").header(HttpHeaders.AUTHORIZATION, signIn(username))
                .contentType(MediaType.APPLICATION_JSON).content(json(body)));
    }

    /** {@code username} is given the transfer's receiving task by the destination Branch Manager (test fixture). */
    protected void holdReceiving(String username, long order) {
        holdReceiving("TRANSFER_RECEIVING", order, userId(username), destManager.getId());
    }

    protected long userId(String username) {
        return jdbc.queryForObject("SELECT id FROM user_account WHERE username = ?", Long.class, username);
    }

    protected ResultActions arrive(long order) throws Exception {
        holdReceiving("bmlb", order);
        return arriveAs("bmlb", order, arrivalNote());
    }

    protected ResultActions chooseLate(long order, long product, int quantity) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/discrepancy/decisions")
                .header(HttpHeaders.AUTHORIZATION, signIn("bmlb")).contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("productId", product, "decision", "LATE_DELIVERY", "quantity", quantity))));
    }

    protected long arrive(String manager, long order) throws Exception {
        holdReceiving(manager, order);
        arriveAs(manager, order, arrivalNote()).andExpect(status().isCreated());
        return jdbc.queryForObject("SELECT max(id) FROM goods_receipt_note", Long.class);
    }

    /** Arrived, given to the destination Staff member and recorded: [productId, passed, damaged, ...]. */
    protected long inspected(long order, long... lines) throws Exception {
        long receipt = arrive("bmlb", order);
        assign("bmlb", "INSPECTION", receipt, destStaff).andExpect(status().isOk());
        result("nvlb", order, receipt, lines).andExpect(status().isOk());
        return receipt;
    }

    protected ResultActions result(String recorder, long order, long receipt, long... lines) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < lines.length; i += 3) {
            rows.add(Map.of("productId", lines[i], "passedQty", lines[i + 1], "damagedQty", lines[i + 2]));
        }
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("lines", rows);
        String note = inspectionNoteIfNeeded(receipt, rows);
        if (note != null) {
            body.put("inspectionNote", note);
        }
        return mvc.perform(put(ORDERS + "/" + order + "/receipts/" + receipt + "/result")
                .header(HttpHeaders.AUTHORIZATION, signIn(recorder)).contentType(MediaType.APPLICATION_JSON)
                .content(json(body)));
    }

    private String inspectionNoteIfNeeded(long receipt, List<Map<String, Object>> rows) {
        for (Map<String, Object> row : rows) {
            long productId = ((Number) row.get("productId")).longValue();
            int passed = ((Number) row.get("passedQty")).intValue();
            int damaged = ((Number) row.get("damagedQty")).intValue();
            Integer documentQty = jdbc.queryForObject("SELECT document_qty FROM goods_receipt_note_line "
                    + "WHERE goods_receipt_note_id = ? AND product_id = ?", Integer.class, receipt, productId);
            if (documentQty == null) {
                continue;
            }
            int delivered = passed + damaged;
            if (damaged > 0 || delivered != documentQty) {
                return "Ghi chú kiểm nhận (fixture).";
            }
        }
        return null;
    }

    protected ResultActions confirm(String manager, long order, long receipt) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/receipts/" + receipt + "/confirm")
                .header(HttpHeaders.AUTHORIZATION, signIn(manager)));
    }

    protected ResultActions receiptView(String username, long order, long receipt) throws Exception {
        return mvc.perform(get(ORDERS + "/" + order + "/receipts/" + receipt)
                .header(HttpHeaders.AUTHORIZATION, signIn(username)));
    }

    protected ResultActions view(String username, String path) throws Exception {
        return mvc.perform(get(ORDERS + path).header(HttpHeaders.AUTHORIZATION, signIn(username)));
    }

    /**
     * A decision of an order from before PM 23/11, no longer made through the API: a pending return to the source
     * ({@code RECEIVED_BACK_AT_SOURCE}) or a loss linked to an adjustment ({@code APPROVED_LOSS}).
     */
    protected void legacyDecision(long order, long product, String type, int quantity, Long adjustment) {
        long shortage = jdbc.queryForObject("SELECT id FROM discrepancy_case WHERE transfer_order_id = ? "
                + "AND product_id = ? AND status = 'OPEN'", Long.class, order, product);
        jdbc.update("INSERT INTO discrepancy_resolution_event (discrepancy_case_id, resolution_type, quantity, "
                + "adjustment_request_id, recorded_by, occurred_at) VALUES (?, ?, ?, ?, ?, now())", shortage, type,
                quantity, adjustment, owner.getId());
    }

    protected int stock(long store, long product, String column) {
        return jdbc.queryForObject("SELECT coalesce(max(" + column + "), 0) FROM stock_balance WHERE store_id = ? "
                + "AND product_id = ?", Integer.class, store, product);
    }

    protected int lotStock(long lot, long store, String status) {
        return jdbc.queryForObject("SELECT coalesce(max(quantity), 0) FROM lot_balance WHERE lot_id = ? "
                + "AND store_id = ? AND stock_status = ?", Integer.class, lot, store, status);
    }

    protected long product(String sku, String name, long category) {
        return jdbc.queryForObject("INSERT INTO product (sku, part_name, category_id, base_unit, created_by) "
                + "VALUES (?, ?, ?, 'cái', ?) RETURNING id", Long.class, sku, name, category, owner.getId());
    }
}
