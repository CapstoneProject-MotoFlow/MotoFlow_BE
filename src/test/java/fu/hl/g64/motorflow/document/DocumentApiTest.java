package fu.hl.g64.motorflow.document;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import com.jayway.jsonpath.JsonPath;
import fu.hl.g64.motorflow.sales.SalesOrderTestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * UC-78 Search Documents, UC-79 View Document Detail, UC-80 Print or Export Document.
 * Gia Lâm ({@code store}) holds a paid sale, a confirmed supplier receipt, a transfer from Long Biên and an adjustment
 * request; Long Biên ({@code otherStore}) holds a debt payment and sent the transfer. Documents not posted yet (an open
 * order, a receipt waiting for inspection, a draft adjustment) are never found.
 */
class DocumentApiTest extends SalesOrderTestData {

    private long sale;
    private long salePayment;
    private long openOrder;
    private long receipt;
    private long transfer;
    private long transferReceipt;
    private long debt;
    private long debtPayment;
    private long adjustment;
    private long draft;
    private String thirdManagerToken;

    @BeforeEach
    void createDocuments() throws Exception {
        // 13/10 08:00: 2 pads and 1 oil sold and paid in cash; another order still open.
        sale = createOrder(pad, 2, oil, 1);
        assign(managerToken, "PICKING", sale, staff).andExpect(status().isOk());
        pick(staffToken, sale, 1, pad, 2, null, oil, 1, null).andExpect(status().isOk());
        confirm(managerToken, sale, 1, pad, 2, oil, 1).andExpect(status().isOk());
        mvc.perform(post("/api/v1/sales-orders/" + sale + "/payments").header(HttpHeaders.AUTHORIZATION, managerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("amount", 285_000,
                                "paymentMethod", "CASH", "verified", true, "expectedPayable", 285_000))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.completed").value(true));
        salePayment = id("SELECT id FROM payment WHERE sales_order_id = ?", sale);
        openOrder = createOrder(oil, 1);

        // 14/10: 6 pads from Honda, 1 of them excess Owner refused.
        long purchaseOrder = id("SELECT min(id) FROM purchase_order");
        receipt = id("INSERT INTO goods_receipt_note (receipt_type, purchase_order_id, delivery_document_no, arrived_at, "
                + "status, recorded_by, submitted_at, confirmed_by, confirmed_at) VALUES ('SUPPLIER_DELIVERY', ?, "
                + "'PX-900', '2026-10-14 09:00', 'CONFIRMED', ?, '2026-10-14 10:00', ?, '2026-10-14 11:00') "
                + "RETURNING id", purchaseOrder, staff.getId(), manager.getId());
        jdbc.update("INSERT INTO goods_receipt_note_line (goods_receipt_note_id, product_id, document_qty, "
                + "delivered_qty, passed_qty, excess_qty, excess_decision, unit_price, manufacturer_lot_no) "
                + "VALUES (?, ?, 5, 6, 6, 1, 'REJECTED', 60000, 'HD-01')", receipt, pad);
        jdbc.update("INSERT INTO audit_log (entity_type, entity_id, action, actor_id, occurred_at) "
                + "VALUES ('GOODS_RECEIPT_NOTE', ?, 'GRN_CONFIRMED', ?, '2026-10-14 11:00')", receipt, manager.getId());

        // 15/10: Long Biên sends Gia Lâm 2 oils; the goods have arrived but are not inspected yet.
        transfer = id("INSERT INTO transfer_order (source_store_id, dest_store_id, status, created_by, dispatched_by, "
                + "dispatched_at) VALUES (?, ?, 'IN_TRANSIT', ?, ?, '2026-10-15 09:00') RETURNING id", otherStore,
                store, otherManager.getId(), otherManager.getId());
        jdbc.update("INSERT INTO transfer_order_line (transfer_order_id, product_id, planned_qty, prepared_qty, "
                + "dispatched_qty) VALUES (?, ?, 2, 2, 2)", transfer, oil);
        long period = id("SELECT max(id) FROM inventory_period");
        jdbc.update("INSERT INTO stock_movement (store_id, product_id, inventory_period_id, stock_status, "
                + "quantity_change, unit_cost, value, movement_type, transfer_order_id, performed_by, occurred_at) "
                + "VALUES (?, ?, ?, 'AVAILABLE', -2, 70000, -140000, 'TRANSFER_DISPATCH', ?, ?, '2026-10-15 09:00'), "
                + "(?, ?, ?, 'IN_TRANSIT', 2, 70000, 140000, 'TRANSFER_DISPATCH', ?, ?, '2026-10-15 09:00')",
                otherStore, oil, period, transfer, otherManager.getId(),
                store, oil, period, transfer, otherManager.getId());
        transferReceipt = id("INSERT INTO goods_receipt_note (receipt_type, transfer_order_id, arrived_at) "
                + "VALUES ('TRANSFER_IN', ?, '2026-10-16 08:00') RETURNING id", transfer);

        // 16/10: Anh Tuấn pays 200,000 of an opening debt at Long Biên.
        debt = id("INSERT INTO receivable (origin_type, customer_id, store_id, original_amount, recognized_by, "
                + "recognized_at) VALUES ('OPENING_BALANCE', ?, ?, 500000, ?, '2026-10-01 08:00') RETURNING id",
                customer, otherStore, owner.getId());
        debtPayment = id("INSERT INTO payment (payment_type, amount, tendered_amount, payment_method, status, "
                + "recorded_by, recorded_at, verified_by, verified_at) VALUES ('DEBT_PAYMENT', 200000, 250000, 'CASH', "
                + "'VERIFIED', ?, '2026-10-16 10:00', ?, '2026-10-16 10:00') RETURNING id", otherManager.getId(),
                otherManager.getId());
        jdbc.update("INSERT INTO payment_allocation (payment_id, receivable_id, allocated_amount) VALUES (?, ?, 200000)",
                debtPayment, debt);

        // 17/10: a correction of the receipt waits for Owner; a draft is not a document yet.
        adjustment = id("INSERT INTO adjustment_request (adjustment_type, store_id, goods_receipt_note_id, reason, "
                + "status, requested_by, submitted_at) VALUES ('DOCUMENT_CORRECTION', ?, ?, 'Đếm thừa 1 cái', "
                + "'PENDING', ?, '2026-10-17 09:00') RETURNING id", store, receipt, manager.getId());
        jdbc.update("INSERT INTO adjustment_stock_line (adjustment_request_id, store_id, product_id, stock_status, "
                + "quantity_change) VALUES (?, ?, ?, 'AVAILABLE', -1)", adjustment, store, pad);
        jdbc.update("INSERT INTO audit_log (entity_type, entity_id, action, actor_id, occurred_at) "
                + "VALUES ('ADJUSTMENT_REQUEST', ?, 'SUBMITTED', ?, '2026-10-17 09:00')", adjustment, manager.getId());
        draft = id("INSERT INTO adjustment_request (adjustment_type, store_id, reason, requested_by) "
                + "VALUES ('STOCK_LOSS', ?, 'Vỡ', ?) RETURNING id", store, manager.getId());

        long thirdStore = createStore("Đông Anh");
        createUser("bm3", Role.BRANCH_MANAGER, thirdStore);
        thirdManagerToken = signIn("bm3");
    }

    // ---- UC-78 -------------------------------------------------------------------------------------------------------

    @Test
    void aBranchManagerFindsThePostedDocumentsOfTheirStoreNewestFirst() throws Exception {
        search(managerToken).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(5))
                .andExpect(jsonPath("$.items[*].type").value(contains("ADJUSTMENT", "TRANSFER_ORDER", "GOODS_RECEIPT",
                        "PAYMENT", "SALES_ORDER")))
                .andExpect(jsonPath("$.items[*].id").value(contains((int) adjustment, (int) transfer, (int) receipt,
                        (int) salePayment, (int) sale)))
                .andExpect(jsonPath("$.items[0].number").value("#" + adjustment))
                .andExpect(jsonPath("$.items[0].subType").value("DOCUMENT_CORRECTION"))
                .andExpect(jsonPath("$.items[0].printForms").value(contains("ADJUSTMENT_NOTE")))
                .andExpect(jsonPath("$.items[1].storeName").value("Long Biên"))
                .andExpect(jsonPath("$.items[1].otherStoreName").value("Gia Lâm"))
                .andExpect(jsonPath("$.items[1].documentDate").value("2026-10-15T09:00:00"))
                .andExpect(jsonPath("$.items[2].partnerName").value("Honda"))
                // BR-72: purchase values are Owner's.
                .andExpect(jsonPath("$.items[2].value").value(nullValue()))
                .andExpect(jsonPath("$.items[3].subType").value("ORDER_PAYMENT"))
                .andExpect(jsonPath("$.items[3].value").value(285_000))
                .andExpect(jsonPath("$.items[4].status").value("COMPLETED"))
                .andExpect(jsonPath("$.items[4].subType").value("PAID"))
                .andExpect(jsonPath("$.items[4].partnerName").value("Anh Tuấn"))
                .andExpect(jsonPath("$.items[4].value").value(285_000))
                .andExpect(jsonPath("$.items[4].printForms").value(contains("SALES_INVOICE", "STOCK_ISSUE_NOTE")));

        // The source store sees the transfer too, and its own debt payment.
        search(otherManagerToken).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) debtPayment, (int) transfer)))
                .andExpect(jsonPath("$.items[0].subType").value("DEBT_PAYMENT"))
                .andExpect(jsonPath("$.items[0].storeName").value("Long Biên"))
                .andExpect(jsonPath("$.items[0].partnerName").value("Anh Tuấn"));
        search(thirdManagerToken).andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(0));
    }

    @Test
    void ownerSearchesEveryStoreAndSeesPurchaseValues() throws Exception {
        search(ownerToken).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(6))
                // 5 pads went into stock at 60,000; the refused excess did not.
                .andExpect(jsonPath("$.items[?(@.type == 'GOODS_RECEIPT')].value").value(contains(300_000)));
        search(ownerToken, "storeId", String.valueOf(otherStore)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) debtPayment, (int) transfer)));
    }

    @Test
    void ownerSeesTheValueOfAnAppliedAdjustmentAndABranchManagerDoesNot() throws Exception {
        // Waiting for Owner: nothing posted yet.
        search(ownerToken, "type", "ADJUSTMENT").andExpect(jsonPath("$.items[0].value").value(nullValue()));

        // Applied: one pad of 60,000 đ left the stock.
        jdbc.update("UPDATE adjustment_request SET status = 'APPLIED', decided_by = ?, decided_at = '2026-10-17 10:00', "
                + "applied_at = '2026-10-17 10:00' WHERE id = ?", owner.getId(), adjustment);
        jdbc.update("INSERT INTO stock_movement (store_id, product_id, inventory_period_id, stock_status, "
                + "quantity_change, unit_cost, value, movement_type, adjustment_request_id, performed_by, occurred_at) "
                + "VALUES (?, ?, (SELECT max(id) FROM inventory_period), 'AVAILABLE', -1, 60000, -60000, 'ADJUSTMENT', "
                + "?, ?, '2026-10-17 10:00')", store, pad, adjustment, owner.getId());
        search(ownerToken, "type", "ADJUSTMENT").andExpect(jsonPath("$.items[0].value").value(-60_000));
        search(managerToken, "type", "ADJUSTMENT").andExpect(jsonPath("$.items[0].value").value(nullValue()));
    }

    @Test
    void eachPageOfOneRowShowsTheValueOfThatRowInTheFullList() throws Exception {
        // An applied adjustment, so that a sale, a receipt and an adjustment all have a value to compare.
        jdbc.update("UPDATE adjustment_request SET status = 'APPLIED', decided_by = ?, decided_at = '2026-10-17 10:00', "
                + "applied_at = '2026-10-17 10:00' WHERE id = ?", owner.getId(), adjustment);
        jdbc.update("INSERT INTO stock_movement (store_id, product_id, inventory_period_id, stock_status, "
                + "quantity_change, unit_cost, value, movement_type, adjustment_request_id, performed_by, occurred_at) "
                + "VALUES (?, ?, (SELECT max(id) FROM inventory_period), 'AVAILABLE', -1, 60000, -60000, 'ADJUSTMENT', "
                + "?, ?, '2026-10-17 10:00')", store, pad, adjustment, owner.getId());

        String ownerAll = search(ownerToken, "size", "20").andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertPagesMatchTheFullList(ownerToken, ownerAll, 6);
        // Owner: the sale, the receipt and the applied adjustment each have their value.
        assertEquals(List.of(285_000), JsonPath.read(ownerAll, "$.items[?(@.type == 'SALES_ORDER')].value"));
        assertEquals(List.of(300_000), JsonPath.read(ownerAll, "$.items[?(@.type == 'GOODS_RECEIPT')].value"));
        assertEquals(List.of(-60_000), JsonPath.read(ownerAll, "$.items[?(@.type == 'ADJUSTMENT')].value"));

        // Branch Manager: the sale keeps its value, the purchase and the adjustment have none, on every page too.
        String managerAll = search(managerToken, "size", "20").andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        assertPagesMatchTheFullList(managerToken, managerAll, 5);
        assertEquals(List.of(285_000), JsonPath.read(managerAll, "$.items[?(@.type == 'SALES_ORDER')].value"));
        List<String> managerTypes = JsonPath.read(managerAll, "$.items[*].type");
        List<Object> managerValues = JsonPath.read(managerAll, "$.items[*].value");
        for (int i = 0; i < managerTypes.size(); i++) {
            if (managerTypes.get(i).equals("GOODS_RECEIPT") || managerTypes.get(i).equals("ADJUSTMENT")) {
                assertNull(managerValues.get(i));
            }
        }
    }

    @Test
    void filtersByTypeNumberAndDate() throws Exception {
        search(managerToken, "type", "PAYMENT").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) salePayment)));
        search(managerToken, "type", "SALES_ORDER", "number", "#" + sale).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) sale)));
        search(managerToken, "type", "SALES_ORDER", "number", String.valueOf(openOrder)).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(0));
        search(managerToken, "number", " # " + receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].type").value(hasItem("GOODS_RECEIPT")));
        search(managerToken, "from", "2026-10-14", "to", "2026-10-15").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) transfer, (int) receipt)));
        search(managerToken, "to", "2026-10-13").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) salePayment, (int) sale)));
        search(managerToken, "page", "1", "size", "2").andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(5)).andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.items[*].id").value(contains((int) receipt, (int) salePayment)));
    }

    @Test
    void paginationBoundariesComputeTotalItemsAcrossFullPartialAndEmptyPages() throws Exception {
        // Page 0 with exact pageSize rows must still run count: 5 total for BM, 6 total for Owner.
        search(managerToken, "page", "0", "size", "5").andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(5))
                .andExpect(jsonPath("$.items.length()").value(5));
        search(ownerToken, "page", "0", "size", "5").andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(6))
                .andExpect(jsonPath("$.items.length()").value(5));

        // Last partial page (page > 0, non-empty, < size): total = page * size + rows.size().
        search(managerToken, "page", "1", "size", "3").andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(5))
                .andExpect(jsonPath("$.items[*].id").value(contains((int) salePayment, (int) sale)));

        // Page beyond the end (page > 0, empty rows): must run count and match actual totalItems.
        search(managerToken, "page", "2", "size", "5").andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(5))
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void searchesByNumberOrByPartOfTheCustomerOrSupplierName() throws Exception {
        search(managerToken, "q", "#" + sale, "type", "SALES_ORDER").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) sale)));
        search(managerToken, "q", " " + receipt + " ", "type", "GOODS_RECEIPT").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) receipt)));
        // The customer's sale and payment of Gia Lâm; the debt payment is Long Biên's.
        search(managerToken, "q", "tuấn").andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[*].id").value(contains((int) salePayment, (int) sale)));
        search(managerToken, "q", "TUAN").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) salePayment, (int) sale)));
        search(otherManagerToken, "q", "Tuấn").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) debtPayment)));
        search(ownerToken, "q", "honda").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].type").value(contains("GOODS_RECEIPT")))
                .andExpect(jsonPath("$.items[*].id").value(contains((int) receipt)));
        // % and _ are letters, not wildcards.
        search(ownerToken, "q", "%").andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(0));
        search(ownerToken, "q", "Không có ai").andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(0));
    }

    @Test
    void aCodeWithItsPrefixFindsTheDocumentOfThatTypeOnly() throws Exception {
        search(managerToken, "q", "so-" + sale).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].type").value(contains("SALES_ORDER")))
                .andExpect(jsonPath("$.items[*].id").value(contains((int) sale)));
        search(managerToken, "q", "PN-00" + receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].type").value(contains("GOODS_RECEIPT")))
                .andExpect(jsonPath("$.items[*].id").value(contains((int) receipt)));
        search(managerToken, "q", "DC-" + transfer).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].type").value(contains("TRANSFER_ORDER")))
                .andExpect(jsonPath("$.items[*].id").value(contains((int) transfer)));
        search(managerToken, "q", "DCH-" + adjustment).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].type").value(contains("ADJUSTMENT")))
                .andExpect(jsonPath("$.items[*].id").value(contains((int) adjustment)));
        // DCH is not read as DC: the transfer order is not found by its number with the adjustment prefix.
        search(managerToken, "q", "DCH-" + transfer).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].type").value(not(hasItem("TRANSFER_ORDER"))));
    }

    @Test
    void aCodeOfAnotherTypeFindsNothingAndAnUnknownPrefixIsAPartnerSearch() throws Exception {
        search(managerToken, "q", "PN-" + receipt, "type", "SALES_ORDER").andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(0))
                .andExpect(jsonPath("$.items").isEmpty());
        search(managerToken, "q", "PN-" + receipt, "type", "GOODS_RECEIPT").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) receipt)));
        // XYZ is no prefix of the app: the text is a partner name, so nothing matches it.
        search(ownerToken, "q", "XYZ-" + sale).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(0));
    }

    @Test
    void aBareNumberOrHashFindsEveryTypeWithThatId() throws Exception {
        String hashed = search(managerToken, "q", "#" + receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].type").value(hasItem("GOODS_RECEIPT")))
                .andReturn().getResponse().getContentAsString();
        Integer totalWithHash = JsonPath.read(hashed, "$.totalItems");
        search(managerToken, "q", " " + receipt + " ").andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(totalWithHash));
    }

    @Test
    void theNumberFieldTakesTheCodesWithPrefixesToo() throws Exception {
        search(managerToken, "number", "PN-" + receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].type").value(contains("GOODS_RECEIPT")))
                .andExpect(jsonPath("$.items[*].id").value(contains((int) receipt)));
        search(managerToken, "number", "abc").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG02"));
        search(managerToken, "number", "XYZ-" + receipt).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG02"));
    }

    @Test
    void aConfirmedTransferReceiptBelongsToTheReceivingStore() throws Exception {
        jdbc.update("UPDATE goods_receipt_note SET status = 'CONFIRMED', recorded_by = ?, submitted_at = "
                + "'2026-10-16 09:00', confirmed_by = ?, confirmed_at = '2026-10-16 10:00' WHERE id = ?",
                staff.getId(), manager.getId(), transferReceipt);

        search(managerToken, "type", "GOODS_RECEIPT").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) transferReceipt, (int) receipt)))
                .andExpect(jsonPath("$.items[0].printForms").value(contains("GOODS_RECEIPT_NOTE")));
        search(otherManagerToken, "type", "GOODS_RECEIPT").andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(0));
        detail(managerToken, "GOODS_RECEIPT", transferReceipt).andExpect(status().isOk());
        detail(otherManagerToken, "GOODS_RECEIPT", transferReceipt)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        print(managerToken, "GOODS_RECEIPT", transferReceipt, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.form").value("GOODS_RECEIPT_NOTE"));
    }

    @Test
    void aDebtPaymentBelongsToTheStoreOfTheDebtsItPaid() throws Exception {
        search(otherManagerToken, "type", "PAYMENT").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) debtPayment)));
        search(managerToken, "type", "PAYMENT").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains((int) salePayment)));
        detail(thirdManagerToken, "PAYMENT", debtPayment)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        print(managerToken, "PAYMENT", debtPayment, null)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
    }

    @Test
    void aRejectedOrWithdrawnAdjustmentHasNothingToPrint() throws Exception {
        for (String state : new String[] {"REJECTED", "WITHDRAWN"}) {
            jdbc.update("UPDATE adjustment_request SET status = ? WHERE id = ?", state, adjustment);
            search(managerToken, "type", "ADJUSTMENT").andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].status").value(state))
                    .andExpect(jsonPath("$.items[0].printForms").isEmpty());
            print(managerToken, "ADJUSTMENT", adjustment, null)
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG252"));
        }
    }

    @Test
    void refusesWrongFiltersAndOtherRoles() throws Exception {
        search(managerToken, "from", "2026-10-15", "to", "2026-10-14")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG251"));
        search(managerToken, "number", "PX-900")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MSG02"));
        search(managerToken, "storeId", String.valueOf(otherStore))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        search(managerToken, "storeId", String.valueOf(store)).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(5));
        search(staffToken).andExpect(status().isForbidden());
        detail(staffToken, "SALES_ORDER", sale).andExpect(status().isForbidden());
        print(staffToken, "SALES_ORDER", sale, null).andExpect(status().isForbidden());
    }

    // ---- UC-79 -------------------------------------------------------------------------------------------------------

    @Test
    void aSaleOpensWithItsPaymentsAndHistory() throws Exception {
        detail(managerToken, "SALES_ORDER", sale).andExpect(status().isOk())
                .andExpect(jsonPath("$.document.number").value("#" + sale))
                .andExpect(jsonPath("$.content.status").value("COMPLETED"))
                .andExpect(jsonPath("$.content.total").value(285_000))
                .andExpect(jsonPath("$.sources").isEmpty())
                .andExpect(jsonPath("$.related[0].recordType").value("PAYMENT"))
                .andExpect(jsonPath("$.related[0].id").value(salePayment))
                .andExpect(jsonPath("$.related[0].documentType").value("PAYMENT"))
                .andExpect(jsonPath("$.related[0].note").value("ORDER_PAYMENT"))
                .andExpect(jsonPath("$.adjustments").isEmpty())
                .andExpect(jsonPath("$.history[0].action").value("SALES_ORDER_CREATED"))
                .andExpect(jsonPath("$.history[0].actorName").value("Test bm"))
                .andExpect(jsonPath("$.history[*].action").value(hasItem("SALES_ORDER_COMPLETED")));

        detail(otherManagerToken, "SALES_ORDER", sale)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        // An order still being sold is not a posted document.
        detail(managerToken, "SALES_ORDER", openOrder)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG250"));
        detail(managerToken, "PAYMENT", 999_999)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG250"));
    }

    @Test
    void aReceiptOpensWithItsPurchaseOrderAndAdjustmentsAndHidesPricesFromTheBranchManager() throws Exception {
        detail(managerToken, "GOODS_RECEIPT", receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.content.deliveryDocumentNo").value("PX-900"))
                .andExpect(jsonPath("$.content.lines[0].unitPrice").value(nullValue()))
                .andExpect(jsonPath("$.sources[0].recordType").value("PURCHASE_ORDER"))
                .andExpect(jsonPath("$.sources[0].documentType").value(nullValue()))
                .andExpect(jsonPath("$.adjustments[0].id").value(adjustment))
                .andExpect(jsonPath("$.adjustments[0].status").value("PENDING"))
                .andExpect(jsonPath("$.adjustments[0].reason").value("Đếm thừa 1 cái"))
                .andExpect(jsonPath("$.history[0].action").value("GRN_CONFIRMED"));
        detail(ownerToken, "GOODS_RECEIPT", receipt).andExpect(status().isOk())
                .andExpect(jsonPath("$.content.lines[0].unitPrice").value(60_000))
                .andExpect(jsonPath("$.document.value").value(300_000));
        detail(managerToken, "GOODS_RECEIPT", transferReceipt)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG250"));
    }

    @Test
    void aTransferOpensForBothStoresWithItsReceipts() throws Exception {
        detail(otherManagerToken, "TRANSFER_ORDER", transfer).andExpect(status().isOk())
                .andExpect(jsonPath("$.content.status").value("IN_TRANSIT"))
                .andExpect(jsonPath("$.content.lines[0].dispatchedQty").value(2))
                .andExpect(jsonPath("$.related[0].recordType").value("GOODS_RECEIPT"))
                .andExpect(jsonPath("$.related[0].id").value(transferReceipt))
                .andExpect(jsonPath("$.related[0].documentType").value(nullValue()))
                .andExpect(jsonPath("$.related[0].note").value("TRANSFER_IN"));
        detail(managerToken, "TRANSFER_ORDER", transfer).andExpect(status().isOk());
        detail(thirdManagerToken, "TRANSFER_ORDER", transfer)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
    }

    @Test
    void aPaymentOpensWithWhatItPaid() throws Exception {
        detail(otherManagerToken, "PAYMENT", debtPayment).andExpect(status().isOk())
                .andExpect(jsonPath("$.content.paymentType").value("DEBT_PAYMENT"))
                .andExpect(jsonPath("$.content.changeGiven").value(50_000))
                .andExpect(jsonPath("$.content.customerName").value("Anh Tuấn"))
                .andExpect(jsonPath("$.content.allocations[0].receivableId").value(debt))
                .andExpect(jsonPath("$.content.allocations[0].amount").value(200_000))
                .andExpect(jsonPath("$.sources[0].recordType").value("RECEIVABLE"))
                .andExpect(jsonPath("$.sources[0].status").value("OPEN"))
                .andExpect(jsonPath("$.history[*].action").value(contains("RECORDED", "VERIFIED")))
                .andExpect(jsonPath("$.history[0].actorName").value("Test bm2"));
        detail(managerToken, "PAYMENT", debtPayment).andExpect(status().isForbidden());
        detail(managerToken, "PAYMENT", salePayment).andExpect(status().isOk())
                .andExpect(jsonPath("$.sources[0].recordType").value("SALES_ORDER"))
                .andExpect(jsonPath("$.sources[0].documentType").value("SALES_ORDER"));
    }

    @Test
    void aPaymentOfSeveralDebtsListsEachDebtThenItsSale() throws Exception {
        long creditSale = id("INSERT INTO receivable (origin_type, customer_id, store_id, sales_order_id, "
                + "original_amount, recognized_by, recognized_at) VALUES ('CREDIT_SALE', ?, ?, ?, 300000, ?, "
                + "'2026-10-02 08:00') RETURNING id", customer, otherStore, openOrder, owner.getId());
        long settled = id("INSERT INTO receivable (origin_type, customer_id, store_id, original_amount, recognized_by, "
                + "recognized_at, settled_at) VALUES ('OPENING_BALANCE', ?, ?, 100000, ?, '2026-10-01 08:00', "
                + "'2026-10-16 10:00') RETURNING id", customer, otherStore, owner.getId());
        jdbc.update("INSERT INTO payment_allocation (payment_id, receivable_id, allocated_amount) VALUES (?, ?, 50000), "
                + "(?, ?, 100000)", debtPayment, creditSale, debtPayment, settled);

        detail(otherManagerToken, "PAYMENT", debtPayment).andExpect(status().isOk())
                .andExpect(jsonPath("$.content.allocations[*].receivableId").value(contains((int) debt,
                        (int) creditSale, (int) settled)))
                .andExpect(jsonPath("$.sources[*].recordType").value(contains("RECEIVABLE", "RECEIVABLE",
                        "SALES_ORDER", "RECEIVABLE")))
                .andExpect(jsonPath("$.sources[*].id").value(contains((int) debt, (int) creditSale, (int) openOrder,
                        (int) settled)))
                .andExpect(jsonPath("$.sources[*].status").value(contains("OPEN", "OPEN", "AWAITING_PICKING", "SETTLED")));
    }

    @Test
    void anAdjustmentOpensWithTheDocumentItCorrects() throws Exception {
        detail(managerToken, "ADJUSTMENT", adjustment).andExpect(status().isOk())
                .andExpect(jsonPath("$.content.adjustmentType").value("DOCUMENT_CORRECTION"))
                .andExpect(jsonPath("$.content.requestedBy").value("Test bm"))
                .andExpect(jsonPath("$.content.stockLines[0].sku").value("MA-PHANH-01"))
                .andExpect(jsonPath("$.content.stockLines[0].quantityChange").value(-1))
                .andExpect(jsonPath("$.sources[0].recordType").value("GOODS_RECEIPT"))
                .andExpect(jsonPath("$.sources[0].documentType").value("GOODS_RECEIPT"))
                .andExpect(jsonPath("$.history[0].action").value("SUBMITTED"));
        detail(managerToken, "ADJUSTMENT", draft)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG250"));
    }

    // ---- UC-80 -------------------------------------------------------------------------------------------------------

    @Test
    void theInvoiceCountsAPaymentWithItsAppliedCorrections() throws Exception {
        // BR-49: an applied correction finds that only 235,000 đ of the 285,000 đ was taken.
        long correction = id("INSERT INTO adjustment_request (adjustment_type, store_id, payment_id, reason, status, "
                + "requested_by, decided_by, decided_at, applied_at) VALUES ('DOCUMENT_CORRECTION', ?, ?, "
                + "'Ghi nhầm số tiền', 'APPLIED', ?, ?, '2026-10-13 10:00', '2026-10-13 10:00') RETURNING id", store,
                salePayment, owner.getId(), owner.getId());
        jdbc.update("INSERT INTO adjustment_amount_line (adjustment_request_id, payment_id, amount_change) "
                + "VALUES (?, ?, -50000)", correction, salePayment);
        print(managerToken, "SALES_ORDER", sale, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.total").value(285_000))
                .andExpect(jsonPath("$.totals.paid").value(235_000))
                .andExpect(jsonPath("$.totals.amountDue").value(50_000));
        // The 50,000 đ left is put on credit at 30,000 đ, later corrected up by 20,000 đ: nothing is due any more.
        long credit = id("INSERT INTO receivable (origin_type, customer_id, store_id, sales_order_id, "
                + "original_amount, recognized_by, recognized_at) VALUES ('CREDIT_SALE', ?, ?, ?, 30000, ?, "
                + "'2026-10-13 10:00') RETURNING id", customer, store, sale, manager.getId());
        long debtCorrection = id("INSERT INTO adjustment_request (adjustment_type, store_id, receivable_id, reason, "
                + "status, requested_by, decided_by, decided_at, applied_at) VALUES ('DOCUMENT_CORRECTION', ?, ?, "
                + "'Ghi nhầm số nợ', 'APPLIED', ?, ?, '2026-10-13 11:00', '2026-10-13 11:00') RETURNING id", store,
                credit, owner.getId(), owner.getId());
        jdbc.update("INSERT INTO adjustment_amount_line (adjustment_request_id, receivable_id, amount_change) "
                + "VALUES (?, ?, 20000)", debtCorrection, credit);
        print(managerToken, "SALES_ORDER", sale, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.credit").value(50_000))
                .andExpect(jsonPath("$.totals.amountDue").value(0));
    }

    @Test
    void aCompletedSalePrintsAsAnInvoiceAndAStockIssueNote() throws Exception {
        // HKD item 1: the seller prints the household's tax code (configuration) and its own location code; the
        // customer keeps its own tax code.
        jdbc.update("UPDATE store SET business_location_code = '00001' WHERE store_name = 'Gia Lâm'");
        jdbc.update("UPDATE customer SET tax_code = '0107654321' "
                + "WHERE id = (SELECT customer_id FROM sales_order WHERE id = ?)", sale);
        print(managerToken, "SALES_ORDER", sale, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.store.taxCode").value("0109999999"))
                .andExpect(jsonPath("$.store.businessLocationCode").value("00001"))
                .andExpect(jsonPath("$.counterpart.taxCode").value("0107654321"))
                .andExpect(jsonPath("$.counterpart.businessLocationCode").value(nullValue()))
                .andExpect(jsonPath("$.form").value("SALES_INVOICE"))
                .andExpect(jsonPath("$.number").value("#" + sale))
                .andExpect(jsonPath("$.printedBy").value("Test bm"))
                .andExpect(jsonPath("$.store.name").value("Gia Lâm"))
                .andExpect(jsonPath("$.counterpart.name").value("Anh Tuấn"))
                .andExpect(jsonPath("$.counterpart.phone").value("0912345678"))
                .andExpect(jsonPath("$.lines[0].sku").value("MA-PHANH-01"))
                .andExpect(jsonPath("$.lines[0].quantity").value(2))
                .andExpect(jsonPath("$.lines[0].unitPrice").value(100_000))
                .andExpect(jsonPath("$.lines[0].amount").value(200_000))
                .andExpect(jsonPath("$.lines[1].amount").value(85_000))
                .andExpect(jsonPath("$.totals.total").value(285_000))
                .andExpect(jsonPath("$.totals.discountAmount").value(0))
                .andExpect(jsonPath("$.totals.paid").value(285_000))
                .andExpect(jsonPath("$.totals.credit").value(nullValue()))
                .andExpect(jsonPath("$.note").value("PAID"))
                // HKD item 2a: a household's sales invoice shows no VAT. E-invoice export (PM 08/12): no
                // invoice number is kept, so none is printed.
                .andExpect(jsonPath("$.totals.vatRate").doesNotExist())
                .andExpect(jsonPath("$.totals.vatAmount").doesNotExist())
                .andExpect(jsonPath("$.invoiceNumber").doesNotExist());
        // BR-75: the issue note lists the lots taken, earliest expiry first; no prices.
        print(managerToken, "SALES_ORDER", sale, "STOCK_ISSUE_NOTE").andExpect(status().isOk())
                .andExpect(jsonPath("$.form").value("STOCK_ISSUE_NOTE"))
                .andExpect(jsonPath("$.lines[0].lotId").value(padSoon))
                .andExpect(jsonPath("$.lines[0].quantity").value(2))
                .andExpect(jsonPath("$.lines[0].unitPrice").value(nullValue()))
                .andExpect(jsonPath("$.lines[1].sku").value("NHOT-01"))
                .andExpect(jsonPath("$.totals").value(nullValue()));
        print(managerToken, "SALES_ORDER", sale, "GOODS_RECEIPT_NOTE")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG252"));
        print(managerToken, "SALES_ORDER", openOrder, null)
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG250"));
    }

    @Test
    void aCancelledSaleHasNothingToPrint() throws Exception {
        mvc.perform(post("/api/v1/sales-orders/" + openOrder + "/cancel").header(HttpHeaders.AUTHORIZATION, managerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("reason", "Khách đổi ý"))))
                .andExpect(status().isOk());
        search(managerToken, "number", "#" + openOrder, "type", "SALES_ORDER").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("CANCELLED"))
                .andExpect(jsonPath("$.items[0].printForms").isEmpty());
        print(managerToken, "SALES_ORDER", openOrder, null)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG252"));
    }

    @Test
    void otherDocumentsPrintTheirOwnForms() throws Exception {
        // HKD item 1: both stores of a transfer print the household's tax code and their own location code.
        jdbc.update("UPDATE store SET business_location_code = '00001' WHERE store_name = 'Gia Lâm'");
        jdbc.update("UPDATE store SET business_location_code = '00002' WHERE store_name = 'Long Biên'");
        jdbc.update("UPDATE transfer_order SET deliverer_name = 'Anh Bình', vehicle_plate_no = '29C-678.90' "
                + "WHERE id = ?", transfer);
        print(otherManagerToken, "TRANSFER_ORDER", transfer, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.form").value("STOCK_ISSUE_NOTE"))
                // HKD item 6a: an internal transfer note, with its carrier, and no invoice.
                .andExpect(jsonPath("$.title").value("Phiếu chuyển kho nội bộ"))
                .andExpect(jsonPath("$.note").value("Hàng chuyển kho nội bộ, không lập hóa đơn"))
                .andExpect(jsonPath("$.transport.delivererName").value("Anh Bình"))
                .andExpect(jsonPath("$.transport.vehiclePlateNo").value("29C-678.90"))
                .andExpect(jsonPath("$.store.name").value("Long Biên"))
                .andExpect(jsonPath("$.store.taxCode").value("0109999999"))
                .andExpect(jsonPath("$.store.businessLocationCode").value("00002"))
                .andExpect(jsonPath("$.counterpart.name").value("Gia Lâm"))
                .andExpect(jsonPath("$.counterpart.taxCode").value("0109999999"))
                .andExpect(jsonPath("$.counterpart.businessLocationCode").value("00001"))
                .andExpect(jsonPath("$.lines[0].sku").value("NHOT-01"))
                .andExpect(jsonPath("$.lines[0].quantity").value(2));

        // A store without a location code prints none; a supplier never has one.
        jdbc.update("UPDATE store SET business_location_code = NULL WHERE store_name = 'Gia Lâm'");
        print(managerToken, "GOODS_RECEIPT", receipt, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.form").value("GOODS_RECEIPT_NOTE"))
                .andExpect(jsonPath("$.store.taxCode").value("0109999999"))
                .andExpect(jsonPath("$.store.businessLocationCode").value(nullValue()))
                .andExpect(jsonPath("$.counterpart.name").value("Honda"))
                .andExpect(jsonPath("$.counterpart.businessLocationCode").value(nullValue()))
                .andExpect(jsonPath("$.note").value("PX-900"))
                .andExpect(jsonPath("$.lines[0].quantity").value(5))
                .andExpect(jsonPath("$.lines[0].manufacturerLotNo").value("HD-01"))
                .andExpect(jsonPath("$.lines[0].unitPrice").value(nullValue()))
                .andExpect(jsonPath("$.totals").value(nullValue()));
        print(ownerToken, "GOODS_RECEIPT", receipt, "GOODS_RECEIPT_NOTE").andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].unitPrice").value(60_000))
                .andExpect(jsonPath("$.lines[0].amount").value(300_000))
                .andExpect(jsonPath("$.totals.total").value(300_000));

        print(otherManagerToken, "PAYMENT", debtPayment, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.form").value("PAYMENT_RECEIPT"))
                .andExpect(jsonPath("$.counterpart.name").value("Anh Tuấn"))
                .andExpect(jsonPath("$.counterpart.address").value("Gia Lâm"))
                .andExpect(jsonPath("$.payment.amount").value(200_000))
                .andExpect(jsonPath("$.payment.changeGiven").value(50_000))
                .andExpect(jsonPath("$.payment.allocations[0].receivableId").value(debt))
                .andExpect(jsonPath("$.totals.total").value(200_000));

        print(managerToken, "ADJUSTMENT", adjustment, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.form").value("ADJUSTMENT_NOTE"))
                .andExpect(jsonPath("$.lines[0].quantity").value(-1))
                .andExpect(jsonPath("$.note").value("Đếm thừa 1 cái"));
        print(thirdManagerToken, "ADJUSTMENT", adjustment, null)
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
    }

    // ---- helpers -----------------------------------------------------------------------------------------------------

    /** Each page of one row shows the type, id and value that the same row has in the full list. */
    private void assertPagesMatchTheFullList(String token, String all, int total) throws Exception {
        assertEquals(total, (int) JsonPath.read(all, "$.totalItems"));
        for (int page = 0; page < total; page++) {
            String one = search(token, "size", "1", "page", String.valueOf(page)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(1)).andReturn().getResponse().getContentAsString();
            String row = "$.items[" + page + "].";
            Object type = JsonPath.read(all, row + "type");
            Object id = JsonPath.read(all, row + "id");
            Object value = JsonPath.read(all, row + "value");
            assertEquals(type, JsonPath.read(one, "$.items[0].type"));
            assertEquals(id, JsonPath.read(one, "$.items[0].id"));
            assertEquals(value, JsonPath.read(one, "$.items[0].value"));
        }
    }

    private ResultActions search(String token, String... parameters) throws Exception {
        var request = get("/api/v1/documents").header(HttpHeaders.AUTHORIZATION, token);
        for (int i = 0; i < parameters.length; i += 2) {
            request.param(parameters[i], parameters[i + 1]);
        }
        return mvc.perform(request);
    }

    private ResultActions detail(String token, String type, long id) throws Exception {
        return mvc.perform(get("/api/v1/documents/" + type + "/" + id).header(HttpHeaders.AUTHORIZATION, token));
    }

    private ResultActions print(String token, String type, long id, String form) throws Exception {
        var request = get("/api/v1/documents/" + type + "/" + id + "/print").header(HttpHeaders.AUTHORIZATION, token);
        if (form != null) {
            request.param("form", form);
        }
        return mvc.perform(request);
    }
}
