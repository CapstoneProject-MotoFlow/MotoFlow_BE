package fu.hl.g64.motorflow.partner;

import com.jayway.jsonpath.JsonPath;
import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SupplierApiTest extends IntegrationTest {

    private static final String PASSWORD = "Owner2026pass";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private UserAccountRepository users;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JsonMapper jsonMapper;

    private UserAccount owner;
    private String ownerToken;

    @BeforeEach
    void setUp() throws Exception {
        resetDatabaseAndClock();
        owner = createUser("owner", Role.OWNER, null);
        ownerToken = signIn("owner");
    }

    @Test
    void createsAnActiveSupplierWithAUniqueName() throws Exception {
        Map<String, Object> body = supplier("Công ty Phụ tùng Minh Phát");
        body.put("supplierCode", "TU-NHAP"); // Ignored: a supplier is identified by its id and unique name.
        String location = send(post("/api/v1/suppliers"), body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.supplierCode").doesNotExist())
                .andExpect(jsonPath("$.supplierName").value("Công ty Phụ tùng Minh Phát"))
                .andExpect(jsonPath("$.contactName").value("Anh Minh"))
                .andExpect(jsonPath("$.taxCode").value("0101234567"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        assertThat(location).startsWith("/api/v1/suppliers/");
        assertThat(jdbc.queryForObject("SELECT actor_id FROM audit_log WHERE action = 'SUPPLIER_CREATED'", Long.class))
                .isEqualTo(owner.getId());

        send(post("/api/v1/suppliers"), supplier(" CÔNG TY PHỤ TÙNG MINH PHÁT "))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG78"))
                .andExpect(jsonPath("$.message").value("Tên nhà cung cấp CÔNG TY PHỤ TÙNG MINH PHÁT đã tồn tại."));
        send(post("/api/v1/suppliers"), supplier("Công  ty Phụ tùng   Minh Phát"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG78"));
        send(post("/api/v1/suppliers"), supplier("  Nhớt   Đông Á "))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.supplierName").value("Nhớt Đông Á"));
    }

    @Test
    void theDatabaseAlsoRejectsADuplicateSupplierName() {
        jdbc.update("INSERT INTO supplier (supplier_name) VALUES ('Minh Phát')");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO supplier (supplier_name) VALUES ('MINH PHÁT')"))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void invalidFieldsAreListed() throws Exception {
        Map<String, Object> body = supplier(" ");
        body.put("email", "not-an-email");
        body.put("phone", "12ab");
        body.put("taxCode", "12345");
        body.put("contactName", " ");
        send(post("/api/v1/suppliers"), body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG02"))
                .andExpect(jsonPath("$.fieldErrors.supplierName").value("Vui lòng nhập tên nhà cung cấp."))
                .andExpect(jsonPath("$.fieldErrors.contactName").value("Vui lòng nhập tên người liên hệ."))
                .andExpect(jsonPath("$.fieldErrors.email").exists())
                .andExpect(jsonPath("$.fieldErrors.phone").exists())
                .andExpect(jsonPath("$.fieldErrors.taxCode").exists());

        Map<String, Object> noPhone = supplier("Minh Phát");
        noPhone.remove("phone");
        send(post("/api/v1/suppliers"), noPhone)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors.phone").exists());
    }

    @Test
    void anUpdateChangesTheDetailsAndTheSupplierCanBeDeactivated() throws Exception {
        long id = createdId(send(post("/api/v1/suppliers"), supplier("Minh Phát")));
        createdId(send(post("/api/v1/suppliers"), supplier("Hưng Thịnh")));
        Map<String, Object> body = supplier("Minh Phát mới");
        body.put("supplierCode", "NCC99");
        body.put("contactName", "Chị Lan");
        body.put("taxCode", "0101234567-001");

        send(put("/api/v1/suppliers/{id}", id), body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.supplierCode").doesNotExist())
                .andExpect(jsonPath("$.supplierName").value("Minh Phát mới"))
                .andExpect(jsonPath("$.contactName").value("Chị Lan"))
                .andExpect(jsonPath("$.taxCode").value("0101234567-001"));
        send(put("/api/v1/suppliers/{id}", id), supplier("minh phát mới")).andExpect(status().isOk());
        send(put("/api/v1/suppliers/{id}", id), supplier("HƯNG THỊNH"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG78"));

        send(post("/api/v1/suppliers/{id}/deactivate", id)).andExpect(status().isNoContent());
        send(get("/api/v1/suppliers/{id}", id)).andExpect(jsonPath("$.supplier.status").value("INACTIVE"));
        send(post("/api/v1/suppliers/{id}/deactivate", id)).andExpect(status().isNoContent());
        send(post("/api/v1/suppliers/{id}/activate", id)).andExpect(status().isNoContent());
        send(get("/api/v1/suppliers/{id}", id)).andExpect(jsonPath("$.supplier.status").value("ACTIVE"));
        assertThat(jdbc.queryForList("SELECT action FROM audit_log WHERE entity_id = ? AND entity_type = 'SUPPLIER' "
                        + "ORDER BY id", String.class, id))
                .containsExactly("SUPPLIER_CREATED", "SUPPLIER_UPDATED", "SUPPLIER_UPDATED",
                        "SUPPLIER_DEACTIVATED", "SUPPLIER_ACTIVATED");

        send(put("/api/v1/suppliers/{id}", 999999), body)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG73"));
        send(get("/api/v1/suppliers/999999"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG73"));
    }

    @Test
    void twoPeopleSavingTheSameSupplierAtOnceDoNotOverwriteEachOther() throws Exception {
        long id = createdId(send(post("/api/v1/suppliers"), supplier("Minh Phát")));
        Map<String, Object> ours = supplier("Minh Phát của tôi");
        ours.put("expectedUpdatedAt", jdbc.queryForObject("SELECT to_char(updated_at, "
                + "'YYYY-MM-DD\"T\"HH24:MI:SS.US') FROM supplier WHERE id = ?", String.class, id));
        String theirSave = "UPDATE supplier SET contact_name = ?, updated_at = updated_at + interval '1 minute' "
                + "WHERE id = ?";

        whileAnotherTransactionHoldsTheRow(theirSave, () -> send(put("/api/v1/suppliers/{id}", id), ours),
                "Chị Lan", id)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG391"));
        // Changing the status saves every column too, so it must not bring the old contact back.
        whileAnotherTransactionHoldsTheRow(theirSave, () -> send(post("/api/v1/suppliers/{id}/deactivate", id)),
                "Chị Hoa", id)
                .andExpect(status().isNoContent());
        send(get("/api/v1/suppliers/{id}", id))
                .andExpect(jsonPath("$.supplier.supplierName").value("Minh Phát"))
                .andExpect(jsonPath("$.supplier.contactName").value("Chị Hoa"))
                .andExpect(jsonPath("$.supplier.status").value("INACTIVE"));
    }

    @Test
    void theListFindsByNameOrPhoneSortsByNameAndPages() throws Exception {
        // Created out of name order, so the list order shows it sorts by name rather than by id.
        long closed = createdId(send(post("/api/v1/suppliers"), supplier("Vỏ xe Sao Vàng")));
        send(post("/api/v1/suppliers/{id}/deactivate", closed)).andExpect(status().isNoContent());
        long dongA = createdId(send(post("/api/v1/suppliers"), supplier("Nhớt Đông Á")));
        Map<String, Object> second = supplier("Phụ tùng Hưng Thịnh");
        second.put("phone", "0912 345 678");
        long hungThinh = createdId(send(post("/api/v1/suppliers"), second));

        send(get("/api/v1/suppliers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", contains((int) dongA, (int) hungThinh, (int) closed)))
                .andExpect(jsonPath("$.items[*].supplierName",
                        contains("Nhớt Đông Á", "Phụ tùng Hưng Thịnh", "Vỏ xe Sao Vàng")))
                .andExpect(jsonPath("$.totalItems").value(3));
        send(get("/api/v1/suppliers?q=PHỤ TÙNG")).andExpect(jsonPath("$.items[*].id", contains((int) hungThinh)));
        send(get("/api/v1/suppliers?q=phu tung")).andExpect(jsonPath("$.items[*].id", contains((int) hungThinh)));
        send(get("/api/v1/suppliers?q=_")).andExpect(jsonPath("$.items", hasSize(0)));
        send(get("/api/v1/suppliers?q=0912345678")).andExpect(jsonPath("$.items[*].id", contains((int) hungThinh)));
        send(get("/api/v1/suppliers?q=NCC001")).andExpect(jsonPath("$.items", hasSize(0)));
        send(get("/api/v1/suppliers?status=INACTIVE")).andExpect(jsonPath("$.items[*].id", contains((int) closed)));
        send(get("/api/v1/suppliers?size=2&page=1"))
                .andExpect(jsonPath("$.items[*].id", contains((int) closed)))
                .andExpect(jsonPath("$.totalItems").value(3))
                .andExpect(jsonPath("$.page").value(1));
    }

    @Test
    void theDetailShowsPurchaseOrdersDeliveriesAndDiscrepancies() throws Exception {
        long supplier = createdId(send(post("/api/v1/suppliers"), supplier("Minh Phát")));
        long other = createdId(send(post("/api/v1/suppliers"), supplier("Hưng Thịnh")));
        long store = createStore("CH01");
        long brake = addProduct("BRK-01", "Má phanh trước");
        long chain = addProduct("CHN-01", "Xích tải");

        long order = addPurchaseOrder(supplier, store, "FULLY_RECEIVED");
        jdbc.update("INSERT INTO purchase_order_line (purchase_order_id, product_id, ordered_qty, purchase_price) "
                + "VALUES (?, ?, 10, 50000), (?, ?, 4, 120000)", order, brake, order, chain);
        long newerOrder = addPurchaseOrder(supplier, store, "AWAITING_DELIVERY");
        long openOrder = addPurchaseOrder(other, store, "AWAITING_DELIVERY");
        jdbc.update("INSERT INTO purchase_order_line (purchase_order_id, product_id, ordered_qty, purchase_price) "
                + "VALUES (?, ?, 3, 50000)", openOrder, brake);
        Long delivery = jdbc.queryForObject("INSERT INTO goods_receipt_note (receipt_type, purchase_order_id, "
                + "delivery_document_no, arrived_at, status, recorded_by, submitted_at, confirmed_by, confirmed_at) "
                + "VALUES ('SUPPLIER_DELIVERY', ?, 'PX-001', '2026-10-10 09:00', 'CONFIRMED', ?, '2026-10-10 10:00', ?, "
                + "'2026-10-10 11:00') RETURNING id", Long.class, order, owner.getId(), createUser("bm01", Role.BRANCH_MANAGER,
                store).getId());
        jdbc.update("INSERT INTO discrepancy_case (source_type, goods_receipt_note_id, product_id, short_qty, opened_at) "
                + "VALUES ('SUPPLIER', ?, ?, 2, '2026-10-10 11:00')", delivery, brake);

        jdbc.update("INSERT INTO goods_receipt_note_line (goods_receipt_note_id, product_id, document_qty, delivered_qty, "
                + "passed_qty, excess_qty, excess_decision, unit_price) VALUES (?, ?, 10, 8, 8, 0, 'NOT_APPLICABLE', 50000)",
                delivery, brake);

        send(get("/api/v1/suppliers/{id}", supplier))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.supplier.supplierName").value("Minh Phát"))
                .andExpect(jsonPath("$.openOrderCount").value(1))
                .andExpect(jsonPath("$.outstandingValue").value(0))
                .andExpect(jsonPath("$.receivedValueThisYear").value(400000))
                .andExpect(jsonPath("$.purchaseOrderCount").value(2))
                .andExpect(jsonPath("$.purchaseOrders[*].id", contains((int) newerOrder, (int) order)))
                .andExpect(jsonPath("$.purchaseOrders[1].storeName").value("Cửa hàng CH01"))
                .andExpect(jsonPath("$.purchaseOrders[1].lineCount").value(2))
                .andExpect(jsonPath("$.purchaseOrders[1].orderedValue").value(980000))
                .andExpect(jsonPath("$.purchaseOrders[0].lineCount").value(0))
                .andExpect(jsonPath("$.deliveryCount").value(1))
                .andExpect(jsonPath("$.deliveries[0].purchaseOrderId").value(order))
                .andExpect(jsonPath("$.deliveries[0].deliveryDocumentNo").value("PX-001"))
                .andExpect(jsonPath("$.deliveries[0].status").value("CONFIRMED"))
                .andExpect(jsonPath("$.discrepancyCount").value(1))
                .andExpect(jsonPath("$.openDiscrepancyCount").value(1))
                .andExpect(jsonPath("$.discrepancies[0].sku").value("BRK-01"))
                .andExpect(jsonPath("$.discrepancies[0].shortQty").value(2))
                .andExpect(jsonPath("$.discrepancies[0].deliveryId").value(delivery));
        send(get("/api/v1/suppliers/{id}", other))
                .andExpect(jsonPath("$.outstandingValue").value(150000))
                .andExpect(jsonPath("$.purchaseOrders[0].outstandingValue").value(150000))
                .andExpect(jsonPath("$.receivedValueThisYear").value(0))
                .andExpect(jsonPath("$.purchaseOrderCount").value(1))
                .andExpect(jsonPath("$.deliveries", hasSize(0)))
                .andExpect(jsonPath("$.openDiscrepancyCount").value(0));
    }

    @Test
    void onlyTheOwnerManagesSuppliers() throws Exception {
        long store = createStore("CH01");
        createUser("bm01", Role.BRANCH_MANAGER, store);
        createUser("admin01", Role.ADMIN, null);
        for (String username : new String[] {"bm01", "admin01"}) {
            String token = signIn(username);
            mvc.perform(get("/api/v1/suppliers").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
            mvc.perform(post("/api/v1/suppliers").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(jsonMapper.writeValueAsString(supplier("Minh Phát"))))
                    .andExpect(status().isForbidden());
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM supplier", Long.class)).isZero();
    }

    @Test
    void ownerAndBranchManagerGetTheSupplierOptionsSortedWithTheirStatus() throws Exception {
        long store = createStore("CH01");
        createUser("bm01", Role.BRANCH_MANAGER, store);
        long closed = createdId(send(post("/api/v1/suppliers"), supplier("Vỏ xe Sao Vàng")));
        send(post("/api/v1/suppliers/{id}/deactivate", closed)).andExpect(status().isNoContent());
        createdId(send(post("/api/v1/suppliers"), supplier("Nhớt Đông Á")));
        Map<String, Object> second = supplier("Phụ tùng Hưng Thịnh");
        second.put("phone", "0912 345 678");
        createdId(send(post("/api/v1/suppliers"), second));

        for (String token : new String[] {ownerToken, signIn("bm01")}) {
            mvc.perform(get("/api/v1/suppliers/options").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[*].supplierName",
                            contains("Nhớt Đông Á", "Phụ tùng Hưng Thịnh", "Vỏ xe Sao Vàng")))
                    .andExpect(jsonPath("$[2].id").value((int) closed))
                    .andExpect(jsonPath("$[2].status").value("INACTIVE"))
                    .andExpect(jsonPath("$[0].status").value("ACTIVE"));
            mvc.perform(get("/api/v1/suppliers/options?q=phu tung").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .andExpect(jsonPath("$", hasSize(1)))
                    .andExpect(jsonPath("$[0].supplierName").value("Phụ tùng Hưng Thịnh"));
            mvc.perform(get("/api/v1/suppliers/options?q=0912345678").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .andExpect(jsonPath("$[*].supplierName", contains("Phụ tùng Hưng Thịnh")));
        }
    }

    @Test
    void theSupplierOptionsSizeIsDefaultedAndClamped() throws Exception {
        jdbc.update("INSERT INTO supplier (supplier_name) SELECT 'NCC ' || lpad(g::text, 3, '0') "
                + "FROM generate_series(1, 55) g");
        send(get("/api/v1/suppliers/options")).andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(20)))
                .andExpect(jsonPath("$[0].supplierName").value("NCC 001"));
        send(get("/api/v1/suppliers/options?size=500")).andExpect(jsonPath("$", hasSize(50)));
        send(get("/api/v1/suppliers/options?size=0")).andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    void staffAndAdminDoNotReadTheSupplierOptions() throws Exception {
        long store = createStore("CH01");
        createUser("staff01", Role.STAFF, store);
        createUser("admin01", Role.ADMIN, null);
        for (String username : new String[] {"staff01", "admin01"}) {
            mvc.perform(get("/api/v1/suppliers/options").header(HttpHeaders.AUTHORIZATION, "Bearer " + signIn(username)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        }
    }

    private Map<String, Object> supplier(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("supplierName", name);
        body.put("contactName", "Anh Minh");
        body.put("phone", "0241234567");
        body.put("email", "lienhe@minhphat.vn");
        body.put("address", "Hà Nội");
        body.put("taxCode", "0101234567");
        return body;
    }

    private long createStore(String code) {
        return jdbc.queryForObject("INSERT INTO store (store_name, address, status) "
                + "VALUES (?, 'Hà Nội', 'ACTIVE') RETURNING id", Long.class, "Cửa hàng " + code);
    }

    private long addProduct(String sku, String name) {
        Long categoryId = jdbc.queryForObject("INSERT INTO part_category (category_name, vehicle_type) "
                + "VALUES (?, 'MOTORCYCLE') RETURNING id", Long.class, "Nhóm " + sku);
        return jdbc.queryForObject("INSERT INTO product (sku, part_name, category_id, base_unit, created_by) "
                + "VALUES (?, ?, ?, 'Cái', ?) RETURNING id", Long.class, sku, name, categoryId, owner.getId());
    }

    private long addPurchaseOrder(long supplierId, long storeId, String status) {
        return jdbc.queryForObject("INSERT INTO purchase_order (supplier_id, store_id, status, created_by) "
                + "VALUES (?, ?, ?, ?) RETURNING id", Long.class, supplierId, storeId, status, owner.getId());
    }

    private UserAccount createUser(String username, Role role, Long store) {
        LocalDateTime now = LocalDateTime.now(clock);
        String hash = passwordEncoder.encode(PASSWORD);
        UserAccount user = UserAccount.create(username, hash, "Test " + username, role, store, null, now);
        user.changePassword(hash, now);
        return users.save(user);
    }

    private String signIn(String username) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    private ResultActions send(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken));
    }

    private ResultActions send(MockHttpServletRequestBuilder request, Map<String, Object> body) throws Exception {
        return send(request.contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(body)));
    }

    private long createdId(ResultActions created) throws Exception {
        String body = created.andExpect(status().isCreated()).andExpect(header().exists(HttpHeaders.LOCATION))
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }
}
