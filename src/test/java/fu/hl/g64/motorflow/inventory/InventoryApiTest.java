package fu.hl.g64.motorflow.inventory;

import com.jayway.jsonpath.JsonPath;
import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.inventory.dto.NewLotPosting;
import fu.hl.g64.motorflow.inventory.dto.LowStockRow;
import fu.hl.g64.motorflow.inventory.dto.OutPosting;
import fu.hl.g64.motorflow.inventory.entity.StockMovement.SourceRef;
import fu.hl.g64.motorflow.inventory.entity.enums.LotSourceType;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.inventory.repository.StockBalanceRepository;
import fu.hl.g64.motorflow.inventory.service.InventoryPostingService;
import fu.hl.g64.motorflow.support.ApiTestUsers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** UC-47 to UC-51. */
class InventoryApiTest extends ApiTestUsers {

    @Autowired
    private InventoryPostingService posting;
    @Autowired
    private TransactionTemplate tx;
    @Autowired
    private StockBalanceRepository balances;

    private UserAccount owner;
    private long central;
    private long branch;
    private long brake;
    private long chain;
    private long supplier;
    private long po;

    @BeforeEach
    void setUp() {
        resetDatabaseAndClock();
        central = createStore("Kho tổng");
        jdbc.update("UPDATE store SET is_central = TRUE WHERE id = ?", central);
        branch = createStore("Long Biên");
        owner = createUser("owner", Role.OWNER, null);
        createUser("bmkt", Role.BRANCH_MANAGER, central);
        createUser("bm", Role.BRANCH_MANAGER, branch);
        createUser("staff", Role.STAFF, branch);
        long category = jdbc.queryForObject("INSERT INTO part_category (category_name, vehicle_type) "
                + "VALUES ('Phanh', 'MOTORCYCLE') RETURNING id", Long.class);
        brake = product("MA-PHANH", "Má phanh trước", category);
        chain = product("XICH-428", "Xích 428", category);
        supplier = jdbc.queryForObject("INSERT INTO supplier (supplier_name) VALUES ('Honda') "
                + "RETURNING id", Long.class);
        po = jdbc.queryForObject("INSERT INTO purchase_order (supplier_id, store_id, created_by) VALUES (?, ?, ?) "
                + "RETURNING id", Long.class, supplier, central, owner.getId());
        jdbc.update("INSERT INTO pricing_policy (policy_type, expiry_warning_days, effective_from, status, set_by, set_at) "
                + "VALUES ('EXPIRY_WARNING', 30, '2026-01-01', 'ACTIVE', ?, '2026-01-01')", owner.getId());

        // Central: 10 brakes at 100,000 (5 expire 2026-11-01, i.e. within 30 days), 3 chains. Branch: 2 brakes.
        receive(central, brake, 5, 100_000, LocalDate.of(2026, 11, 1));
        receive(central, brake, 5, 100_000, null);
        receive(central, chain, 3, 50_000, LocalDate.of(2026, 10, 1));
        receive(branch, brake, 2, 100_000, null);
        jdbc.update("UPDATE stock_balance SET low_stock_threshold = 5 WHERE store_id = ? AND product_id = ?", branch, brake);
    }

    @Test
    void ownerSeesEveryWarehouseWithValueAndWarnings() throws Exception {
        mvc.perform(get("/api/v1/inventory/stock").header(HttpHeaders.AUTHORIZATION, signIn("owner")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(3))
                .andExpect(jsonPath("$.items[0].sku").value("MA-PHANH"))
                .andExpect(jsonPath("$.items[0].availableQty").value(10))
                .andExpect(jsonPath("$.items[0].nearExpiryQty").value(5))
                .andExpect(jsonPath("$.items[0].stockValue").value(1_000_000))
                .andExpect(jsonPath("$.items[1].sku").value("XICH-428"))
                .andExpect(jsonPath("$.items[1].expiredQty").value(3))
                .andExpect(jsonPath("$.items[2].storeName").value("Long Biên"))
                .andExpect(jsonPath("$.items[2].lowStock").value(true));
    }

    @Test
    void branchManagerSeesOnlyTheirWarehouseAndNoValues() throws Exception {
        String token = signIn("bm");
        mvc.perform(get("/api/v1/inventory/stock").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].storeName").value("Long Biên"))
                .andExpect(jsonPath("$.items[0].stockValue").value(nullValue()));
        mvc.perform(get("/api/v1/inventory/stock?storeId={id}", central).header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        mvc.perform(get("/api/v1/inventory/stock").header(HttpHeaders.AUTHORIZATION, signIn("staff")))
                .andExpect(status().isForbidden());
    }

    @Test
    void centralWarehouseManagerReadsOnlyTheirOwnWarehouse() throws Exception {
        String token = signIn("bmkt");
        mvc.perform(get("/api/v1/inventory/stock").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[*].storeName", contains("Kho tổng", "Kho tổng")));
        mvc.perform(get("/api/v1/inventory/stock?storeId={id}", branch).header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        mvc.perform(get("/api/v1/inventory/stock/{s}/{p}", branch, brake).header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        mvc.perform(get("/api/v1/inventory/movements?storeId={id}", branch).header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
    }

    @Test
    void parentCategoryFilterIncludesItsChildren() throws Exception {
        long parent = jdbc.queryForObject("INSERT INTO part_category (category_name, vehicle_type) "
                + "VALUES ('Hệ thống dừng', 'MOTORCYCLE') RETURNING id", Long.class);
        jdbc.update("UPDATE part_category SET parent_id = ? WHERE category_name = 'Phanh'", parent);
        mvc.perform(get("/api/v1/inventory/stock?categoryId={id}", parent)
                        .header(HttpHeaders.AUTHORIZATION, signIn("owner")))
                .andExpect(jsonPath("$.totalItems").value(3));
    }

    @Test
    void filtersBySearchTextAndLowStock() throws Exception {
        String token = signIn("owner");
        mvc.perform(get("/api/v1/inventory/stock?q=xích").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(jsonPath("$.items[*].sku", contains("XICH-428")));
        mvc.perform(get("/api/v1/inventory/stock?lowStockOnly=true").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(jsonPath("$.items[*].storeName", contains("Long Biên")));
    }

    @Test
    void filtersByAvailableQuantityRange() throws Exception {
        // Available: central brake 10, central chain 3, branch brake 2; both ends are included.
        stock("owner", "?minQty=3&maxQty=10")
                .andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[*].availableQty", contains(10, 3)));
        stock("owner", "?maxQty=2").andExpect(jsonPath("$.items[*].storeName", contains("Long Biên")));
        stock("owner", "?minQty=11").andExpect(jsonPath("$.totalItems").value(0));
        stock("owner", "?minQty=5&maxQty=2")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG263"));
        stock("owner", "?minQty=-1")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG263"));
    }

    @Test
    void storageAreaFilterIgnoresCase() throws Exception {
        place(branch, brake, "Kệ A", "A-03");
        place(central, chain, "Kệ B", null);
        stock("owner", "?storageArea=KỆ A").andExpect(jsonPath("$.items[*].storeName", contains("Long Biên")));
        stock("owner", "?storageArea=Kệ").andExpect(jsonPath("$.totalItems").value(0));
    }

    @Test
    void theDefectiveAreaListsEveryPartWithGoodsThatCannotBeSold() throws Exception {
        // GVHD 20/11: the chain is shelved on Kệ A but has a damaged unit; the branch brake waits to go back.
        place(central, chain, "Kệ A", null);
        place(central, brake, "Kệ A", null);
        jdbc.update("UPDATE stock_balance SET available_qty = available_qty - 1, damaged_qty = 1 "
                + "WHERE store_id = ? AND product_id = ?", central, chain);
        jdbc.update("UPDATE stock_balance SET awaiting_supplier_return_qty = 1 WHERE store_id = ? AND product_id = ?",
                branch, brake);
        stock("owner", "?storageArea=khu hàng lỗi")
                .andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[*].defectiveArea", contains("Khu hàng lỗi", "Khu hàng lỗi")));
        stock("owner", "?storageArea=Kệ A")
                .andExpect(jsonPath("$.items[*].sku", containsInAnyOrder("MA-PHANH", "XICH-428")));
        stock("owner", "?q=MA-PHANH&storeId=" + central)
                .andExpect(jsonPath("$.items[0].defectiveArea").value(nullValue()));
    }

    @Test
    void theDefectiveAreaKeepsAPartWithNothingAvailableAndAcceptsADecomposedName() throws Exception {
        place(central, chain, "Kệ A", null);
        jdbc.update("UPDATE stock_balance SET available_qty = 0, damaged_qty = 2 WHERE store_id = ? AND product_id = ?",
                central, chain);
        stock("owner", "?storageArea=Khu hàng lỗi&storeId=" + central)
                .andExpect(jsonPath("$.items[*].sku", contains("XICH-428")))
                .andExpect(jsonPath("$.items[0].availableQty").value(0));
        stock("owner", "?storageArea=" + java.text.Normalizer.normalize("Khu hàng lỗi", java.text.Normalizer.Form.NFD)
                + "&storeId=" + central)
                .andExpect(jsonPath("$.items[*].sku", contains("XICH-428")));
    }

    @Test
    void zeroStockIsHiddenUnlessAskedFor() throws Exception {
        placeWithThreshold(branch, chain, 4);
        stock("bm", "").andExpect(jsonPath("$.items[*].sku", contains("MA-PHANH")));
        stock("bm", "?includeZero=true").andExpect(jsonPath("$.items[*].sku", contains("MA-PHANH", "XICH-428")));
        stock("bm", "?lowStockOnly=true").andExpect(jsonPath("$.items[*].sku", contains("MA-PHANH", "XICH-428")));
    }

    @Test
    void unavailableStockStaysListedWithoutAvailableStock() throws Exception {
        jdbc.update("INSERT INTO stock_balance (store_id, product_id, damaged_qty, updated_at) VALUES (?, ?, 2, now())",
                branch, chain);
        stock("bm", "").andExpect(jsonPath("$.items[*].sku", contains("MA-PHANH")));
        stock("bm", "?unavailableOnly=true")
                .andExpect(jsonPath("$.items[*].sku", contains("XICH-428")))
                .andExpect(jsonPath("$.items[0].onHandQty").value(2))
                .andExpect(jsonPath("$.items[0].availableQty").value(0));
    }

    @Test
    void expiryAlertFollowsTheLotsAndTheWarningWindow() throws Exception {
        stock("owner", "?expiryAlertOnly=true").andExpect(jsonPath("$.items[*].sku", contains("MA-PHANH", "XICH-428")));

        jdbc.update("DELETE FROM pricing_policy WHERE policy_type = 'EXPIRY_WARNING'");
        clearCaches(); // the expiry warning was removed with SQL, behind the application cache
        stock("owner", "?expiryAlertOnly=true").andExpect(jsonPath("$.items[*].sku", contains("XICH-428")));

        jdbc.update("UPDATE lot SET status = 'EXPIRED', expiry_date = '2026-12-31' WHERE store_id = ?", branch);
        stock("owner", "?expiryAlertOnly=true").andExpect(jsonPath("$.items[*].storeName", contains("Kho tổng", "Long Biên")));
    }

    @Test
    void searchFindsOemCodesAndBins() throws Exception {
        jdbc.update("INSERT INTO product_oem_code (product_id, oem_code) VALUES (?, '45121-KVB-900')", chain);
        place(branch, brake, "Kệ A", "A-03");
        stock("owner", "?q=kvb-9").andExpect(jsonPath("$.items[*].sku", contains("XICH-428")));
        stock("owner", "?q=xich 428").andExpect(jsonPath("$.items[*].sku", contains("XICH-428")));
        stock("owner", "?q=_").andExpect(jsonPath("$.totalItems").value(0));
        stock("owner", "?q=8931234").andExpect(jsonPath("$.totalItems").value(0));
        stock("owner", "?q=a-03").andExpect(jsonPath("$.items[*].storeName", contains("Long Biên")));
    }

    @Test
    void rowCarriesProductStatusAndOnHandWithoutInTransit() throws Exception {
        jdbc.update("UPDATE product SET status = 'DISCONTINUED' WHERE id = ?", chain);
        jdbc.update("UPDATE stock_balance SET wrong_item_qty = 1, in_transit_qty = 7 WHERE store_id = ? AND product_id = ?",
                central, chain);
        stock("bmkt", "?q=xích")
                .andExpect(jsonPath("$.items[0].productStatus").value("DISCONTINUED"))
                .andExpect(jsonPath("$.items[0].onHandQty").value(4));
    }

    @Test
    void storageAreasAreDistinctAndStayInTheWarehouseInScope() throws Exception {
        place(branch, brake, "Kệ B", null);
        place(central, brake, "Kệ B", null);
        place(central, chain, "Kệ A", null);
        // GVHD 20/11: every warehouse has the defective area, shelved or not.
        stock("owner", "/storage-areas").andExpect(jsonPath("$", contains("Kệ A", "Kệ B", "Khu hàng lỗi")));
        stock("owner", "/storage-areas?storeId=" + branch).andExpect(jsonPath("$", contains("Kệ B", "Khu hàng lỗi")));
        stock("bm", "/storage-areas").andExpect(jsonPath("$", contains("Kệ B", "Khu hàng lỗi")));
        stock("bm", "/storage-areas?storeId=" + central).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        stock("owner", "/storage-areas?storeId=9999").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MSG52"));
        stock("staff", "/storage-areas").andExpect(status().isForbidden());
    }

    @Test
    void summaryMatchesTheRowsOfTheList() throws Exception {
        placeWithThreshold(branch, chain, 4);
        place(central, chain, "Kệ A", null);
        long third = product("GUONG-XE", "Gương", jdbc.queryForObject("SELECT category_id FROM product WHERE id = ?",
                Long.class, brake));
        jdbc.update("INSERT INTO stock_balance (store_id, product_id, damaged_qty, updated_at) VALUES (?, ?, 2, now())",
                central, third);
        jdbc.update("INSERT INTO stock_balance (store_id, product_id, in_transit_qty, updated_at) VALUES (?, ?, 2, now())",
                branch, third);

        String rows = stock("owner", "?includeZero=true&size=100").andReturn().getResponse().getContentAsString();
        List<Integer> onHand = JsonPath.read(rows, "$.items[?(@.onHandQty > 0)].onHandQty");
        assertThat(onHand).hasSize(4);
        stock("owner", "/summary")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.withStock").value(onHand.size()))
                .andExpect(jsonPath("$.lowStock").value(total("?lowStockOnly=true")))
                .andExpect(jsonPath("$.unavailable").value(total("?unavailableOnly=true")))
                .andExpect(jsonPath("$.expiryAlert").value(total("?expiryAlertOnly=true")));
        assertThat(List.of(total("?lowStockOnly=true"), total("?unavailableOnly=true"), total("?expiryAlertOnly=true")))
                .containsExactly(2, 1, 2);
    }

    @Test
    void summaryFollowsTheFilterAndTheWarehouseInScope() throws Exception {
        place(central, chain, "Kệ A", null);
        stock("owner", "/summary?storeId=" + branch).andExpect(jsonPath("$.withStock").value(1))
                .andExpect(jsonPath("$.lowStock").value(1))
                .andExpect(jsonPath("$.expiryAlert").value(0));
        stock("owner", "/summary?q=xích").andExpect(jsonPath("$.withStock").value(1));
        stock("owner", "/summary?storageArea=kệ a").andExpect(jsonPath("$.withStock").value(1))
                .andExpect(jsonPath("$.expiryAlert").value(1));
        stock("owner", "/summary?categoryId=999999").andExpect(status().isOk());
        stock("bm", "/summary").andExpect(jsonPath("$.withStock").value(1));
        stock("bm", "/summary?storeId=" + central).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        stock("staff", "/summary").andExpect(status().isForbidden());
    }

    @Test
    void stockDetailSplitsByLotAndHidesPurchasePriceFromManagers() throws Exception {
        mvc.perform(get("/api/v1/inventory/stock/{s}/{p}", central, brake).header(HttpHeaders.AUTHORIZATION, signIn("owner")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lots[*].expiryState", contains("NEAR_EXPIRY", "NO_EXPIRY")))
                .andExpect(jsonPath("$.lots[0].supplierName").value("Honda"))
                .andExpect(jsonPath("$.lots[0].purchaseUnitPrice").value(100_000))
                .andExpect(jsonPath("$.movingAvgCost").value(100_000.0))
                .andExpect(jsonPath("$.expiryWarningDays").value(30));
        mvc.perform(get("/api/v1/inventory/stock/{s}/{p}", central, brake).header(HttpHeaders.AUTHORIZATION, signIn("bmkt")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lots[0].purchaseUnitPrice").value(nullValue()))
                .andExpect(jsonPath("$.movingAvgCost").value(nullValue()));
        mvc.perform(get("/api/v1/inventory/stock/{s}/{p}", branch, chain).header(HttpHeaders.AUTHORIZATION, signIn("bm")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MSG89"));
    }

    @Test
    void availabilityShowsSellableStockForTransferPlanning() throws Exception {
        mvc.perform(get("/api/v1/inventory/availability?productIds={a},{b}", brake, chain)
                        .header(HttpHeaders.AUTHORIZATION, signIn("bmkt")))
                .andExpect(status().isOk())
                // Expired chains are not sellable, so no row for them.
                .andExpect(jsonPath("$[*].storeName", contains("Kho tổng", "Long Biên")))
                .andExpect(jsonPath("$[*].sellableQty", contains(10, 2)))
                .andExpect(jsonPath("$[0].central").value(true));
        mvc.perform(get("/api/v1/inventory/availability?productIds={a}", brake).header(HttpHeaders.AUTHORIZATION, signIn("bm")))
                .andExpect(status().isForbidden());
    }

    @Test
    void movementHistoryTracesSourceDocuments() throws Exception {
        long sale = jdbc.queryForObject("INSERT INTO sales_order (store_id, price_type, created_by) VALUES (?, 'RETAIL', ?) "
                + "RETURNING id", Long.class, branch, owner.getId());
        clock.advance(java.time.Duration.ofHours(1));
        tx.execute(s -> posting.takeOut(new OutPosting(branch, brake, StockStatus.AVAILABLE, 1, null,
                MovementType.SALE_ISSUE, SourceRef.salesOrder(sale), owner.getId(), null)));

        mvc.perform(get("/api/v1/inventory/movements?productId={p}", brake).header(HttpHeaders.AUTHORIZATION, signIn("bm")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].movementType", contains("SALE_ISSUE", "RECEIPT_CONFIRMED")))
                .andExpect(jsonPath("$.items[0].sourceType").value("SALES_ORDER"))
                .andExpect(jsonPath("$.items[0].sourceId").value(sale))
                .andExpect(jsonPath("$.items[0].sku").value("MA-PHANH"))
                .andExpect(jsonPath("$.items[0].partName").value("Má phanh trước"))
                .andExpect(jsonPath("$.items[0].quantityChange").value(-1))
                .andExpect(jsonPath("$.items[0].performedByName").value("Test owner"))
                .andExpect(jsonPath("$.items[0].value").value(nullValue()));
        mvc.perform(get("/api/v1/inventory/movements?movementType=SALE_ISSUE").header(HttpHeaders.AUTHORIZATION, signIn("owner")))
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].value").value(-100_000));
        mvc.perform(get("/api/v1/inventory/movements?from=2026-10-14").header(HttpHeaders.AUTHORIZATION, signIn("owner")))
                .andExpect(jsonPath("$.totalItems").value(0));
    }

    @Test
    void managersSetLocationAndThresholdOnlyInTheirOwnWarehouse() throws Exception {
        String token = signIn("bm");
        mvc.perform(put("/api/v1/inventory/stock/{s}/{p}/location", branch, brake).header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("storageArea", "Kệ A", "binLocation", " A-03 "))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.storageArea").value("Kệ A"))
                .andExpect(jsonPath("$.binLocation").value("A-03"));
        // A part not stocked yet gets its row, so it can be placed before the first receipt.
        mvc.perform(put("/api/v1/inventory/stock/{s}/{p}/low-stock-threshold", branch, chain)
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("lowStockThreshold", 4))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lowStock").value(true));
        Map<String, Object> clear = new HashMap<>();
        clear.put("lowStockThreshold", null);
        mvc.perform(put("/api/v1/inventory/stock/{s}/{p}/low-stock-threshold", branch, chain)
                        .header(HttpHeaders.AUTHORIZATION, token).contentType(MediaType.APPLICATION_JSON).content(json(clear)))
                .andExpect(jsonPath("$.lowStockThreshold").value(nullValue()));
        mvc.perform(put("/api/v1/inventory/stock/{s}/{p}/low-stock-threshold", branch, chain)
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("lowStockThreshold", -1))))
                .andExpect(status().isBadRequest());

        mvc.perform(put("/api/v1/inventory/stock/{s}/{p}/location", central, brake).header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("storageArea", "X"))))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/inventory/stock/{s}/{p}/location", central, brake)
                        .header(HttpHeaders.AUTHORIZATION, signIn("owner"))
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("storageArea", "Kho B"))))
                .andExpect(status().isOk());
    }

    // ------------------------------------------------------------------------------------------------------------

    @Test
    void stockListNarrowsToOnePart() throws Exception {
        stock("owner", "?productId=" + brake)
                .andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[*].sku", contains("MA-PHANH", "MA-PHANH")))
                .andExpect(jsonPath("$.items[*].storeName", contains("Kho tổng", "Long Biên")));
    }

    @Test
    void sellableStockLeavesOutExpiredLotsAndTheOrdersThatHoldNoGoods() throws Exception {
        receive(central, brake, 4, 100_000, LocalDate.of(2026, 10, 1));
        order(central, brake, "AWAITING_PICKING", 2, null, null);
        order(central, brake, "PICKED", 3, 2, null);
        order(central, brake, "CONFIRMED", 4, 2, 3);
        order(central, brake, "DRAFT", 5, null, null);
        order(central, brake, "AWAITING_STOCK", 4, null, null);

        // 14 available, 4 in an expired lot, 2 + 2 + 3 held by the open orders.
        stock("owner", "?storeId=" + central + "&productId=" + brake)
                .andExpect(jsonPath("$.items[0].availableQty").value(14))
                .andExpect(jsonPath("$.items[0].expiredQty").value(4))
                .andExpect(jsonPath("$.items[0].sellableQty").value(3))
                .andExpect(jsonPath("$.items[0].reservedQty").value(7));
        stock("owner", "?storeId=" + branch + "&productId=" + brake)
                .andExpect(jsonPath("$.items[0].sellableQty").value(2))
                .andExpect(jsonPath("$.items[0].reservedQty").value(0));
    }

    @Test
    void lowStockUsesSellableStockOnTheListSummaryAndInJob02() throws Exception {
        jdbc.update("UPDATE stock_balance SET low_stock_threshold = 8 WHERE store_id = ? AND product_id = ?", central, brake);
        // 10 available is not below 8, but 3 held by an open order leaves 7.
        order(central, brake, "AWAITING_PICKING", 3, null, null);

        stock("owner", "?storeId=" + central + "&productId=" + brake)
                .andExpect(jsonPath("$.items[0].availableQty").value(10))
                .andExpect(jsonPath("$.items[0].sellableQty").value(7))
                .andExpect(jsonPath("$.items[0].lowStock").value(true));
        assertThat(total("?lowStockOnly=true&storeId=" + central)).isEqualTo(1);
        stock("owner", "/summary?storeId=" + central).andExpect(jsonPath("$.lowStock").value(1));
        var job02 = balances.findBelowThreshold(LocalDate.now(clock)).stream()
                .filter(r -> r.storeId() == central && r.productId() == brake).toList();
        assertThat(job02).extracting(LowStockRow::sellableQty).containsExactly(7);

        // Exactly at the threshold is not below it.
        jdbc.update("UPDATE stock_balance SET low_stock_threshold = 7 WHERE store_id = ? AND product_id = ?", central, brake);
        stock("owner", "?storeId=" + central + "&productId=" + brake)
                .andExpect(jsonPath("$.items[0].lowStock").value(false));
        assertThat(total("?lowStockOnly=true&storeId=" + central)).isZero();
        stock("owner", "/summary?storeId=" + central).andExpect(jsonPath("$.lowStock").value(0));
        assertThat(balances.findBelowThreshold(LocalDate.now(clock)).stream()
                .filter(r -> r.storeId() == central && r.productId() == brake)).isEmpty();
    }

    @Test
    void lowStockAgreesWithJob02WhenPickedAndDeliveredQuantitiesAreMissing() throws Exception {
        receive(central, brake, 4, 100_000, LocalDate.of(2026, 10, 1));
        jdbc.update("UPDATE stock_balance SET low_stock_threshold = 7 WHERE store_id = ? AND product_id = ?", central, brake);
        // Built with JdbcTemplate: the API does not leave a PICKED line unpicked or a CONFIRMED line undelivered.
        order(central, brake, "PICKED", 2, null, null);
        order(central, brake, "CONFIRMED", 3, 2, null);

        // 14 available, 4 expired, 2 held by the PICKED line and 2 by the CONFIRMED line: 6 left, below 7.
        stock("owner", "?storeId=" + central + "&productId=" + brake)
                .andExpect(jsonPath("$.items[0].availableQty").value(14))
                .andExpect(jsonPath("$.items[0].sellableQty").value(6))
                .andExpect(jsonPath("$.items[0].lowStock").value(true));
        assertThat(total("?lowStockOnly=true&storeId=" + central)).isEqualTo(1);
        stock("owner", "/summary?storeId=" + central).andExpect(jsonPath("$.lowStock").value(1));
        assertThat(balances.findBelowThreshold(LocalDate.now(clock)).stream()
                .filter(r -> r.storeId() == central && r.productId() == brake)).extracting(LowStockRow::sellableQty)
                .containsExactly(6);

        // At threshold 6 the same part is not below it, and all four readings agree.
        jdbc.update("UPDATE stock_balance SET low_stock_threshold = 6 WHERE store_id = ? AND product_id = ?", central, brake);
        stock("owner", "?storeId=" + central + "&productId=" + brake)
                .andExpect(jsonPath("$.items[0].lowStock").value(false));
        assertThat(total("?lowStockOnly=true&storeId=" + central)).isZero();
        stock("owner", "/summary?storeId=" + central).andExpect(jsonPath("$.lowStock").value(0));
        assertThat(balances.findBelowThreshold(LocalDate.now(clock)).stream()
                .filter(r -> r.storeId() == central && r.productId() == brake)).isEmpty();
    }

    private ResultActions stock(String username, String suffix) throws Exception {
        return mvc.perform(get("/api/v1/inventory/stock" + suffix).header(HttpHeaders.AUTHORIZATION, signIn(username)));
    }

    private int total(String query) throws Exception {
        return JsonPath.read(stock("owner", query).andReturn().getResponse().getContentAsString(), "$.totalItems");
    }

    private void order(long store, long product, String status, int requested, Integer picked, Integer delivered) {
        long id = jdbc.queryForObject("INSERT INTO sales_order (store_id, status, price_type, created_by) "
                + "VALUES (?, ?, 'RETAIL', ?) RETURNING id", Long.class, store, status, owner.getId());
        jdbc.update("INSERT INTO sales_order_line (sales_order_id, line_no, product_id, requested_qty, picked_qty, "
                + "delivered_qty, reference_price, actual_unit_price) VALUES (?, 1, ?, ?, ?, ?, 100000, 100000)", id,
                product, requested, picked, delivered);
    }

    private void place(long store, long product, String area, String bin) {
        jdbc.update("UPDATE stock_balance SET storage_area = ?, bin_location = ? WHERE store_id = ? AND product_id = ?",
                area, bin, store, product);
    }

    private void placeWithThreshold(long store, long product, int threshold) {
        jdbc.update("INSERT INTO stock_balance (store_id, product_id, low_stock_threshold, updated_at) "
                + "VALUES (?, ?, ?, now())", store, product, threshold);
    }

    private long product(String sku, String name, long category) {
        return jdbc.queryForObject("INSERT INTO product (sku, part_name, category_id, base_unit, created_by) "
                + "VALUES (?, ?, ?, 'cái', ?) RETURNING id", Long.class, sku, name, category, owner.getId());
    }

    private void receive(long store, long product, int qty, long price, LocalDate expiry) {
        long grn = jdbc.queryForObject("INSERT INTO goods_receipt_note (receipt_type, purchase_order_id, "
                + "delivery_document_no, arrived_at) VALUES ('SUPPLIER_DELIVERY', ?, ?, now()) RETURNING id", Long.class,
                po, "PX-" + System.nanoTime());
        long line = jdbc.queryForObject("INSERT INTO goods_receipt_note_line (goods_receipt_note_id, product_id, "
                + "document_qty, delivered_qty, passed_qty) VALUES (?, ?, ?, ?, ?) RETURNING id", Long.class,
                grn, product, qty, qty, qty);
        tx.execute(s -> posting.receiveNewLot(new NewLotPosting(store, product, LotSourceType.RECEIPT, line, supplier,
                LocalDate.of(2026, 10, 13), price, null, null, expiry, Map.of(StockStatus.AVAILABLE, qty),
                MovementType.RECEIPT_CONFIRMED, SourceRef.goodsReceiptNote(grn), owner.getId(), null)));
    }
}
