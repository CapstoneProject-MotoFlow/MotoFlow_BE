package fu.hl.g64.motorflow.store;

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
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StoreApiTest extends IntegrationTest {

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
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        resetDatabaseAndClock();
        owner = createUser("owner", Role.OWNER, null);
        token = signIn("owner");
    }

    @Test
    void theLocationOfANewStoreShowsItAndAnUnknownIdGivesMsg52() throws Exception {
        String location = createStore(store("ch01", true)).andExpect(status().isCreated())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);

        mvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.storeName").value("Cửa hàng ch01"))
                .andExpect(jsonPath("$.central").value(true));
        mvc.perform(get("/api/v1/stores/999999").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG52"));
    }

    @Test
    void createsAPlannedStore() throws Exception {
        Map<String, Object> body = new HashMap<>(store("ch01", true));
        body.put("storeName", " Cửa hàng ch01 ");
        createStore(body)
                .andExpect(status().isCreated())
                .andExpect(header().exists(HttpHeaders.LOCATION))
                .andExpect(jsonPath("$.storeName").value("Cửa hàng ch01"))
                .andExpect(jsonPath("$.status").value("PLANNED"))
                .andExpect(jsonPath("$.central").value(true))
                .andExpect(jsonPath("$.managers", hasSize(0)))
                .andExpect(jsonPath("$.productsInStock").value(0));

        assertThat(jdbc.queryForObject("SELECT actor_id FROM audit_log WHERE entity_type = 'STORE' "
                + "AND action = 'STORE_CREATED'", Long.class)).isEqualTo(owner.getId());
    }

    @Test
    void theStoreKeepsItsOptionalBusinessLocationCode() throws Exception {
        // HKD item 1: the household's tax code is in the configuration; a store only has its location code.
        createStore(store("ch02", false)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.businessLocationCode").doesNotExist());
        Map<String, Object> body = new HashMap<>(store("ch01", false));
        body.put("businessLocationCode", "00001");
        long id = createdId(createStore(body).andExpect(status().isCreated())
                .andExpect(jsonPath("$.businessLocationCode").value("00001")));

        Map<String, Object> change = update("PLANNED", false);
        change.put("businessLocationCode", "0101234567-001");
        updateStore(id, change).andExpect(status().isOk())
                .andExpect(jsonPath("$.businessLocationCode").value("0101234567-001"));
        // A form that does not send the code leaves it; only an empty value clears it.
        change.remove("businessLocationCode");
        updateStore(id, change).andExpect(status().isOk())
                .andExpect(jsonPath("$.businessLocationCode").value("0101234567-001"));
        change.put("businessLocationCode", "1234");
        updateStore(id, change).andExpect(status().isBadRequest());
        change.put("businessLocationCode", "");
        updateStore(id, change).andExpect(status().isOk()).andExpect(jsonPath("$.businessLocationCode").doesNotExist());
        assertThat(jdbc.queryForObject("SELECT business_location_code FROM store WHERE id = ?", String.class, id)).isNull();
    }

    @Test
    void storeNameIsUniqueIgnoringCase() throws Exception {
        createStore(store("CH01", false)).andExpect(status().isCreated());
        createStore(store("ch01", false))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG49"))
                .andExpect(jsonPath("$.message").value("Tên cửa hàng Cửa hàng ch01 đã được sử dụng."));

        long other = createdId(createStore(store("CH02", false)));
        Map<String, Object> rename = update("PLANNED", false);
        rename.put("storeName", "CỬA HÀNG CH01");
        updateStore(other, rename)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG49"));
        rename.put("storeName", "Cửa hàng CH02");
        updateStore(other, rename).andExpect(status().isOk());
    }

    @Test
    void theChainHasExactlyOneCentralWarehouse() throws Exception {
        long central = createdId(createStore(store("CH01", true)));
        createStore(store("CH02", true))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG50"))
                .andExpect(jsonPath("$.message").value("Chuỗi đã có kho tổng tại cửa hàng Cửa hàng CH01; mỗi chuỗi chỉ có một kho tổng."));
        long branch = createdId(createStore(store("CH02", false)));

        updateStore(branch, update("ACTIVE", true))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG50"));
        updateStore(central, update("ACTIVE", false))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG51"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM store WHERE is_central", Long.class)).isEqualTo(1);
    }

    @Test
    void theDatabaseAlsoRejectsASecondCentralWarehouse() throws Exception {
        createStore(store("CH01", true)).andExpect(status().isCreated());
        long branch = createdId(createStore(store("CH02", false)));
        assertThatThrownBy(() -> jdbc.update("UPDATE store SET is_central = TRUE WHERE id = ?", branch))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void aStoreClosesOnlyWithNoStockAndNoActiveAccounts() throws Exception {
        long central = createdId(createStore(store("CH01", true)));
        long branch = createdId(createStore(store("CH02", false)));
        openDirectly(branch);

        updateStore(central, update("INACTIVE", true))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG65"));
        updateStore(branch, update("PLANNED", false))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG68"));

        addStock(branch, "SKU1", 0, 2);
        updateStore(branch, update("INACTIVE", false))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG66"))
                .andExpect(jsonPath("$.message").value(startsWith("Kho của cửa hàng còn 1 mã")));
        jdbc.update("UPDATE stock_balance SET in_transit_qty = 0");

        UserAccount staff = createUser("staff01", Role.STAFF, branch);
        createUser("bm01", Role.BRANCH_MANAGER, branch);
        updateStore(branch, update("INACTIVE", false))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG67"))
                .andExpect(jsonPath("$.message").value(startsWith("Cửa hàng còn 2 tài khoản")));
        jdbc.update("UPDATE user_account SET status = 'LOCKED' WHERE store_id = ?", branch);

        updateStore(branch, update("INACTIVE", false))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("INACTIVE"));
        // Closed stores still take edits; they reopen only by going back to planned (PM 02/11).
        jdbc.update("UPDATE user_account SET status = 'ACTIVE' WHERE id = ?", staff.getId());
        updateStore(branch, update("INACTIVE", false)).andExpect(status().isOk());
        updateStore(branch, update("ACTIVE", false))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG83"))
                .andExpect(jsonPath("$.message")
                        .value("Cửa hàng đã ngừng hoạt động phải chuyển về trạng thái chuẩn bị trước khi mở lại."));
        updateStore(branch, update("PLANNED", false))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PLANNED"));

        long planned = createdId(createStore(store("CH03", false)));
        updateStore(planned, update("PLANNED", false)).andExpect(status().isOk());
        updateStore(planned, update("INACTIVE", false)).andExpect(status().isOk());
    }

    @Test
    void updatesTheStore() throws Exception {
        long id = createdId(createStore(store("CH01", false)));
        Map<String, Object> body = update("PLANNED", false);
        body.put("address", "Đà Nẵng");

        updateStore(id, body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.storeName").value("Cửa hàng mới " + id))
                .andExpect(jsonPath("$.status").value("PLANNED"));

        assertThat(jdbc.queryForObject("SELECT address FROM store WHERE id = ?", String.class, id))
                .isEqualTo("Đà Nẵng");
        updateStore(9999L, update("ACTIVE", false))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG52"));
    }

    @Test
    void listShowsActiveManagersAndProductsInStockAndFilters() throws Exception {
        createStore(store("CH01", true)).andExpect(status().isCreated());
        long branch = createdId(createStore(store("CH02", false)));
        openDirectly(branch);
        createUser("bm01", Role.BRANCH_MANAGER, branch);
        UserAccount locked = createUser("bm02", Role.BRANCH_MANAGER, branch);
        jdbc.update("UPDATE user_account SET status = 'LOCKED' WHERE id = ?", locked.getId());
        addStock(branch, "SKU1", 5, 0);
        addStock(branch, "SKU2", 0, 3);

        listStores("")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].storeName", contains("Cửa hàng CH01", "Cửa hàng CH02")))
                .andExpect(jsonPath("$[1].managers[*].fullName", contains("Test bm01")))
                .andExpect(jsonPath("$[1].managers[0].role").value("BRANCH_MANAGER"))
                .andExpect(jsonPath("$[1].productsInStock").value(1));
        listStores("?status=ACTIVE").andExpect(jsonPath("$[*].id", contains((int) branch)));
        listStores("?central=true").andExpect(jsonPath("$[*].storeName", contains("Cửa hàng CH01")));
        listStores("?q=TEST BM01").andExpect(jsonPath("$[*].id", contains((int) branch)));
        listStores("?q=cua hang ch02").andExpect(jsonPath("$[*].id", contains((int) branch)));
        listStores("?status=OPEN")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG02"));
    }

    @Test
    void aCopyTakesWhereTheTemplateStoresPartsButNoStock() throws Exception {
        long template = createdId(createStore(store("CH01", true)));
        long placed = addProduct("SKU1", "ACTIVE");
        long discontinued = addProduct("SKU2", "DISCONTINUED");
        long stockOnly = addProduct("SKU3", "ACTIVE");
        jdbc.update("INSERT INTO stock_balance (store_id, product_id, available_qty, damaged_qty, storage_area, "
                + "bin_location, low_stock_threshold) VALUES (?, ?, 10, 2, 'Khu A', 'A-01', 5)", template, placed);
        jdbc.update("INSERT INTO stock_balance (store_id, product_id, bin_location) VALUES (?, ?, 'B-01')",
                template, discontinued);
        jdbc.update("INSERT INTO stock_balance (store_id, product_id, available_qty) VALUES (?, ?, 3)",
                template, stockOnly);

        String body = copyStore(template, store("CH02", false))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.LOCATION, startsWith("/api/v1/stores/")))
                .andExpect(jsonPath("$.store.storeName").value("Cửa hàng CH02"))
                .andExpect(jsonPath("$.store.status").value("PLANNED"))
                .andExpect(jsonPath("$.store.copiedFromStoreId").value(template))
                .andExpect(jsonPath("$.store.central").value(false))
                .andExpect(jsonPath("$.store.productsInStock").value(0))
                .andExpect(jsonPath("$.copiedPartSettings").value(1))
                .andReturn().getResponse().getContentAsString();
        long copy = ((Number) JsonPath.read(body, "$.store.id")).longValue();

        assertThat(jdbc.queryForList("SELECT * FROM stock_balance WHERE store_id = ?", copy))
                .singleElement()
                .satisfies(row -> assertThat(row)
                        .containsEntry("product_id", placed)
                        .containsEntry("storage_area", "Khu A").containsEntry("bin_location", "A-01")
                        .containsEntry("low_stock_threshold", 5)
                        .containsEntry("available_qty", 0).containsEntry("damaged_qty", 0));
        assertThat(jdbc.queryForObject("SELECT available_qty FROM stock_balance WHERE store_id = ? AND product_id = ?",
                Integer.class, template, placed)).isEqualTo(10);
        assertThat(jdbc.queryForMap("SELECT entity_id, actor_id FROM audit_log WHERE action = 'STORE_COPIED'"))
                .containsEntry("entity_id", copy).containsEntry("actor_id", owner.getId());
        mvc.perform(get("/api/v1/stores/{id}", copy).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.copiedFromStoreId").value(template));
        mvc.perform(get("/api/v1/stores/{id}", template).header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(jsonPath("$.copiedFromStoreId").doesNotExist());
    }

    @Test
    void aPartWithOnlyOneOfItsSettingsIsCopiedToo() throws Exception {
        long template = createdId(createStore(store("CH01", true)));
        long thresholdOnly = addProduct("SKU4", "ACTIVE");
        long areaOnly = addProduct("SKU5", "ACTIVE");
        long binOnly = addProduct("SKU6", "ACTIVE");
        jdbc.update("INSERT INTO stock_balance (store_id, product_id, low_stock_threshold) VALUES (?, ?, 4)",
                template, thresholdOnly);
        jdbc.update("INSERT INTO stock_balance (store_id, product_id, storage_area) VALUES (?, ?, 'Khu B')",
                template, areaOnly);
        jdbc.update("INSERT INTO stock_balance (store_id, product_id, bin_location) VALUES (?, ?, 'C-03')",
                template, binOnly);

        String body = copyStore(template, store("CH02", false))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.copiedPartSettings").value(3))
                .andReturn().getResponse().getContentAsString();
        long copy = ((Number) JsonPath.read(body, "$.store.id")).longValue();

        assertThat(jdbc.queryForList("SELECT product_id, storage_area, bin_location, low_stock_threshold, "
                + "available_qty FROM stock_balance WHERE store_id = ? ORDER BY product_id", copy))
                .containsExactly(
                        settings(thresholdOnly, null, null, 4),
                        settings(areaOnly, "Khu B", null, null),
                        settings(binOnly, null, "C-03", null));
    }

    private static Map<String, Object> settings(long product, String area, String bin, Integer threshold) {
        Map<String, Object> row = new HashMap<>();
        row.put("product_id", product);
        row.put("storage_area", area);
        row.put("bin_location", bin);
        row.put("low_stock_threshold", threshold);
        row.put("available_qty", 0);
        return row;
    }

    @Test
    void aCopyNeedsAnExistingTemplateAndAFreeName() throws Exception {
        long template = createdId(createStore(store("CH01", false)));
        copyStore(999999L, store("CH02", false))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG52"));
        copyStore(template, store("ch01", false))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG49"));
        copyStore(template, Map.of("storeName", " "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG02"))
                .andExpect(jsonPath("$.fieldErrors.storeName").exists());

        createUser("admin01", Role.ADMIN, null);
        copyStore(signIn("admin01"), template, store("CH02", false))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.copiedPartSettings").value(0));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_balance", Long.class)).isZero();
    }

    @Test
    void invalidFieldsAreListed() throws Exception {
        createStore(Map.of("storeName", "", "central", false))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG02"))
                .andExpect(jsonPath("$.fieldErrors.storeName").exists())
                .andExpect(jsonPath("$.fieldErrors.address").exists());
    }

    @Test
    void aPlannedStoreOpensOnlyWithAManagerPartsToSellAndTheirPrices() throws Exception {
        long id = createdId(createStore(store("CH01", false)));
        updateStore(id, update("ACTIVE", false))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG79"))
                .andExpect(jsonPath("$.message").value("Cửa hàng không thể hoạt động do chưa có người quản lý."));
        UserAccount locked = createUser("bm01", Role.BRANCH_MANAGER, id);
        jdbc.update("UPDATE user_account SET status = 'LOCKED' WHERE id = ?", locked.getId());
        updateStore(id, update("ACTIVE", false)).andExpect(jsonPath("$.code").value("MSG79"));
        createUser("bm02", Role.BRANCH_MANAGER, id);

        updateStore(id, update("ACTIVE", false))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG80"))
                .andExpect(jsonPath("$.message").value("Cửa hàng không thể hoạt động do chưa cấu hình hàng bán."));
        long stopped = addProduct("SKU0", "DISCONTINUED");
        jdbc.update("INSERT INTO stock_balance (store_id, product_id) VALUES (?, ?)", id, stopped);
        updateStore(id, update("ACTIVE", false)).andExpect(jsonPath("$.code").value("MSG80"));

        long brake = addProduct("SKU1", "ACTIVE");
        long chain = addProduct("SKU2", "ACTIVE");
        jdbc.update("INSERT INTO stock_balance (store_id, product_id) VALUES (?, ?), (?, ?)", id, brake, id, chain);
        addRetailPrice(brake, LocalDateTime.now(clock).minusDays(1));
        addRetailPrice(chain, LocalDateTime.now(clock).plusDays(1)); // Not in effect yet.
        updateStore(id, update("ACTIVE", false))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG81"))
                .andExpect(jsonPath("$.message").value("Cửa hàng không thể hoạt động do chưa thiết lập giá bán cho 1 phụ tùng."));

        addRetailPrice(chain, LocalDateTime.now(clock).minusHours(1));
        updateStore(id, update("ACTIVE", false))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void theOwnerMayManageAStoreAndThatLetsItOpen() throws Exception {
        long id = createdId(createStore(store("CH01", false)));
        long brake = addProduct("SKU1", "ACTIVE");
        jdbc.update("INSERT INTO stock_balance (store_id, product_id) VALUES (?, ?)", id, brake);
        addRetailPrice(brake, LocalDateTime.now(clock).minusDays(1));

        setOwnerManager(id, owner.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ownerManagerId").value(owner.getId()))
                .andExpect(jsonPath("$.managers[0].fullName").value("Test owner"))
                .andExpect(jsonPath("$.managers[0].role").value("OWNER"));
        listStores("?q=test owner").andExpect(jsonPath("$[*].id", contains((int) id)));
        updateStore(id, update("ACTIVE", false)).andExpect(status().isOk());

        UserAccount staff = createUser("staff01", Role.STAFF, id);
        setOwnerManager(id, staff.getId())
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG82"));
        setOwnerManager(9999L, owner.getId())
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG52"));

        // Closing the store ends the Owner managing it, and a closed store takes no manager.
        jdbc.update("UPDATE user_account SET status = 'LOCKED' WHERE id = ?", staff.getId());
        updateStore(id, update("INACTIVE", false))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ownerManagerId").doesNotExist());
        setOwnerManager(id, owner.getId())
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG46"));
        setOwnerManager(id, null).andExpect(status().isOk());
        assertThat(jdbc.queryForList("SELECT action FROM audit_log WHERE action LIKE 'STORE_OWNER%' ORDER BY id",
                String.class)).containsExactly("STORE_OWNER_MANAGER_SET", "STORE_OWNER_MANAGER_REMOVED",
                "STORE_OWNER_MANAGER_REMOVED");
        assertThat(jdbc.queryForObject("SELECT reason FROM audit_log WHERE action = 'STORE_OWNER_MANAGER_REMOVED' "
                + "ORDER BY id LIMIT 1", String.class)).isEqualTo("Đóng cửa hàng");
    }

    @Test
    void aClosedStoreReopensThroughPlannedAndTheOpeningChecks() throws Exception {
        long id = createdId(createStore(store("CH01", false)));
        UserAccount bm = createUser("bm01", Role.BRANCH_MANAGER, id);
        long brake = addProduct("SKU1", "ACTIVE");
        jdbc.update("INSERT INTO stock_balance (store_id, product_id) VALUES (?, ?)", id, brake);
        addRetailPrice(brake, LocalDateTime.now(clock).minusDays(1));
        updateStore(id, update("ACTIVE", false)).andExpect(status().isOk());

        jdbc.update("UPDATE user_account SET status = 'LOCKED' WHERE id = ?", bm.getId());
        updateStore(id, update("INACTIVE", false)).andExpect(status().isOk());
        updateStore(id, update("ACTIVE", false)).andExpect(jsonPath("$.code").value("MSG83"));
        updateStore(id, update("PLANNED", false)).andExpect(status().isOk());

        // Back to planned, the store takes a manager again and must pass MSG79-MSG81 to open.
        updateStore(id, update("ACTIVE", false))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG79"));
        setOwnerManager(id, owner.getId()).andExpect(status().isOk());
        updateStore(id, update("ACTIVE", false))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        updateStore(id, update("PLANNED", false))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG68"))
                .andExpect(jsonPath("$.message").value("Cửa hàng đã mở thì không thể quay lại trạng thái chuẩn bị."));
    }

    @Test
    void theEmployeesOfAStoreListManagersFirstWithTheirStatus() throws Exception {
        long id = createdId(createStore(store("CH01", false)));
        long other = createdId(createStore(store("CH02", false)));
        createUser("staff02", Role.STAFF, id, "Bình");
        UserAccount lockedStaff = createUser("staff01", Role.STAFF, id, "An");
        jdbc.update("UPDATE user_account SET status = 'LOCKED' WHERE id = ?", lockedStaff.getId());
        createUser("bm01", Role.BRANCH_MANAGER, id, "Cường");
        createUser("bm02", Role.BRANCH_MANAGER, other, "Dũng");
        setOwnerManager(id, owner.getId()).andExpect(status().isOk());

        employees(token, id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].fullName", contains("Test owner", "Cường", "An", "Bình")))
                .andExpect(jsonPath("$[*].role", contains("OWNER", "BRANCH_MANAGER", "STAFF", "STAFF")))
                .andExpect(jsonPath("$[2].status").value("LOCKED"))
                .andExpect(jsonPath("$[0].phone").doesNotExist());
        employees(token, other).andExpect(jsonPath("$[*].fullName", contains("Dũng")));
        employees(token, 9999L).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG52"));

        createUser("admin01", Role.ADMIN, null);
        employees(signIn("admin01"), id).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(4)));
        employees(signIn("bm01"), id).andExpect(status().isForbidden());
    }

    @Test
    void branchManagersMayNotManageStores() throws Exception {
        long id = createdId(createStore(store("CH01", false)));
        createUser("bm01", Role.BRANCH_MANAGER, id);
        String bm = signIn("bm01");
        mvc.perform(get("/api/v1/stores").header(HttpHeaders.AUTHORIZATION, "Bearer " + bm))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        copyStore(bm, id, store("CH02", false))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
    }

    private Map<String, Object> store(String code, boolean central) {
        return Map.of("storeName", "Cửa hàng " + code, "address", "Hà Nội", "phone", "0241234567",
                "central", central);
    }

    private Map<String, Object> update(String status, boolean central) {
        return new HashMap<>(Map.of("address", "Hà Nội", "status", status, "central", central));
    }

    private void addStock(long storeId, String sku, int available, int inTransit) {
        Long categoryId = jdbc.queryForObject("INSERT INTO part_category (category_name, vehicle_type) "
                + "VALUES (?, 'MOTORCYCLE') RETURNING id", Long.class, "Nhóm " + sku);
        Long productId = jdbc.queryForObject("INSERT INTO product (sku, part_name, category_id, base_unit, created_by) "
                + "VALUES (?, 'Phụ tùng', ?, 'Cái', ?) RETURNING id", Long.class, sku, categoryId, owner.getId());
        jdbc.update("INSERT INTO stock_balance (store_id, product_id, available_qty, in_transit_qty) VALUES (?, ?, ?, ?)",
                storeId, productId, available, inTransit);
    }

    private long addProduct(String sku, String status) {
        Long categoryId = jdbc.queryForObject("INSERT INTO part_category (category_name, vehicle_type) "
                + "VALUES (?, 'MOTORCYCLE') RETURNING id", Long.class, "Nhóm " + sku);
        return jdbc.queryForObject("INSERT INTO product (sku, part_name, category_id, base_unit, status, created_by) "
                + "VALUES (?, 'Phụ tùng', ?, 'Cái', ?, ?) RETURNING id", Long.class, sku, categoryId, status, owner.getId());
    }

    /** Opens a store without the opening checks, for tests about something else. */
    private void openDirectly(long storeId) {
        jdbc.update("UPDATE store SET status = 'ACTIVE' WHERE id = ?", storeId);
    }

    private void addRetailPrice(long productId, LocalDateTime effectiveFrom) {
        jdbc.update("INSERT INTO pricing_policy (policy_type, product_id, unit_price, effective_from, status, set_by, set_at) "
                + "VALUES ('RETAIL_PRICE', ?, 150000, ?, 'ACTIVE', ?, ?)", productId, effectiveFrom, owner.getId(),
                LocalDateTime.now(clock));
    }

    private UserAccount createUser(String username, Role role, Long store) {
        return createUser(username, role, store, "Test " + username);
    }

    private UserAccount createUser(String username, Role role, Long store, String fullName) {
        LocalDateTime now = LocalDateTime.now(clock);
        String hash = passwordEncoder.encode(PASSWORD);
        UserAccount user = UserAccount.create(username, hash, fullName, role, store, null, now);
        user.changePassword(hash, now);
        return users.save(user);
    }

    private String signIn(String username) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.accessToken");
    }

    private ResultActions listStores(String query) throws Exception {
        return mvc.perform(get("/api/v1/stores" + query).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private ResultActions createStore(Map<String, Object> body) throws Exception {
        return mvc.perform(post("/api/v1/stores").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(body)));
    }

    private ResultActions copyStore(long templateId, Map<String, Object> body) throws Exception {
        return copyStore(token, templateId, body);
    }

    /** {@code body} as for {@link #store}; a copy has no {@code central} flag. */
    private ResultActions copyStore(String bearer, long templateId, Map<String, Object> body) throws Exception {
        Map<String, Object> request = new HashMap<>(body);
        request.remove("central");
        return mvc.perform(post("/api/v1/stores/{id}/copy", templateId).header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer)
                .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(request)));
    }

    /** Without a {@code storeName} in the body, the store is renamed to "Cửa hàng mới {id}" (names are unique). */
    private ResultActions updateStore(long id, Map<String, Object> body) throws Exception {
        Map<String, Object> withName = new HashMap<>(body);
        withName.putIfAbsent("storeName", "Cửa hàng mới " + id);
        return mvc.perform(put("/api/v1/stores/{id}", id).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(withName)));
    }

    private ResultActions setOwnerManager(long storeId, Long ownerId) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("ownerId", ownerId);
        return mvc.perform(put("/api/v1/stores/{id}/owner-manager", storeId).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(body)));
    }

    private ResultActions employees(String bearer, long storeId) throws Exception {
        return mvc.perform(get("/api/v1/stores/{id}/employees", storeId).header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer));
    }

    private long createdId(ResultActions created) throws Exception {
        String body = created.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }
}
