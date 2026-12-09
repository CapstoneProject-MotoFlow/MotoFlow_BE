package fu.hl.g64.motorflow.report;

import fu.hl.g64.motorflow.sales.SalesOrderTestData;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * UC-87, UC-102, UC-89 on real sales of today (13/10/2026): a paid order and a credit order, each pad 2 + oil 1 =
 * 285,000 đ (pads cost 60,000 đ, oil 70,000 đ). Then one paid pad is corrected away and one pad is written off.
 */
class ReportApiTest extends SalesOrderTestData {

    private long paidOrder;

    @BeforeEach
    void sales() throws Exception {
        jdbc.update("UPDATE customer SET credit_status = 'ELIGIBLE' WHERE id = ?", customer);
        paidOrder = confirmedOrder();
        send("/api/v1/sales-orders/" + paidOrder + "/payments", Map.of("amount", 285_000,
                "paymentMethod", "BANK_TRANSFER", "transactionReference", "FT" + System.nanoTime(),
                "verified", true, "expectedPayable", moneyNow(paidOrder, "payableNow")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.completed").value(true));
        long creditOrder = confirmedOrder();
        send("/api/v1/sales-orders/" + creditOrder + "/payments", Map.of("amount", 85_000,
                "paymentMethod", "CASH", "verified", true, "expectedPayable", moneyNow(creditOrder, "payableNow")))
                .andExpect(status().isOk());
        send("/api/v1/sales-orders/" + creditOrder + "/credit", Map.of("version", 1, "creditAmount", 200_000,
                "dueDate", TODAY.plusDays(30).toString(), "customerAgreed", true))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));

        long period = id("SELECT inventory_period_id FROM stock_movement LIMIT 1");
        long payment = id("SELECT id FROM payment WHERE sales_order_id = ?", paidOrder);
        // An applied correction: one paid pad was not delivered; it went back to stock and 100,000 đ off the payment.
        long correction = applied("DOCUMENT_CORRECTION", paidOrder);
        jdbc.update("INSERT INTO adjustment_amount_line (adjustment_request_id, payment_id, amount_change) "
                + "VALUES (?, ?, -100000)", correction, payment);
        movement(correction, period, "AVAILABLE", 1);
        // An applied write-off of one damaged pad.
        movement(applied("STOCK_LOSS", null), period, "DAMAGED", -1);
    }

    @Test
    void salesAndCollectionOfTheMonthWithCorrectionsApart() throws Exception {
        report(ownerToken, "/sales-collection?storeId=" + store).andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value("2026-10-01"))
                .andExpect(jsonPath("$.to").value("2026-10-13"))
                .andExpect(jsonPath("$.groupBy").value("DAY"))
                .andExpect(jsonPath("$.periods.length()").value(13))
                .andExpect(jsonPath("$.periods[12].figures.revenue").value(570_000))
                .andExpect(jsonPath("$.periods[0].figures.revenue").value(0))
                .andExpect(jsonPath("$.total.completedOrders").value(2))
                .andExpect(jsonPath("$.total.revenue").value(570_000))
                .andExpect(jsonPath("$.total.orderPayments").value(370_000))
                .andExpect(jsonPath("$.total.totalCollected").value(370_000))
                .andExpect(jsonPath("$.total.cashCollected").value(85_000))
                .andExpect(jsonPath("$.total.transferCollected").value(285_000))
                .andExpect(jsonPath("$.total.creditSales").value(200_000))
                .andExpect(jsonPath("$.total.revenueCorrections").value(-100_000))
                .andExpect(jsonPath("$.total.collectionCorrections").value(-100_000))
                .andExpect(jsonPath("$.total.receivableAtEnd").value(200_000))
                .andExpect(jsonPath("$.stores[*].storeName", contains("Gia Lâm")));

        report(ownerToken, "/sales-collection?from=2026-09-15&to=2026-10-13&groupBy=MONTH")
                .andExpect(jsonPath("$.periods[*].from", contains("2026-09-15", "2026-10-01")))
                .andExpect(jsonPath("$.periods[*].to", contains("2026-09-30", "2026-10-13")))
                .andExpect(jsonPath("$.periods[1].figures.revenue").value(570_000))
                .andExpect(jsonPath("$.stores[*].storeName", contains("Gia Lâm", "Long Biên")))
                .andExpect(jsonPath("$.stores[1].figures.revenue").value(0));

        // Debt left at the end of an earlier day: none yet.
        report(ownerToken, "/sales-collection?to=2026-10-12").andExpect(jsonPath("$.total.receivableAtEnd").value(0));
        // A Branch Manager sees their own store only.
        report(otherManagerToken, "/sales-collection").andExpect(jsonPath("$.total.revenue").value(0))
                .andExpect(jsonPath("$.stores[*].storeName", contains("Long Biên")));
        report(otherManagerToken, "/sales-collection?storeId=" + store).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        report(staffToken, "/sales-collection").andExpect(status().isForbidden());
        report(ownerToken, "/sales-collection?from=2026-10-14&to=2026-10-13").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG264"));
    }

    @Test
    void grossMarginByPartWithCorrectionsAndWriteOffsApart() throws Exception {
        report(ownerToken, "/gross-margin?groupBy=PRODUCT").andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[*].code", contains("MA-PHANH-01", "NHOT-01")))
                .andExpect(jsonPath("$.rows[0].figures.quantity").value(4))
                .andExpect(jsonPath("$.rows[0].figures.revenue").value(400_000))
                .andExpect(jsonPath("$.rows[0].figures.cost").value(240_000))
                .andExpect(jsonPath("$.rows[0].figures.grossMargin").value(160_000))
                .andExpect(jsonPath("$.rows[0].figures.marginRate").value(40.0))
                .andExpect(jsonPath("$.rows[0].figures.correctionRevenue").value(-100_000))
                .andExpect(jsonPath("$.rows[0].figures.correctionCost").value(-60_000))
                .andExpect(jsonPath("$.rows[0].figures.adjustedMargin").value(120_000))
                .andExpect(jsonPath("$.rows[0].figures.writeOffValue").value(60_000))
                .andExpect(jsonPath("$.rows[1].figures.cost").value(140_000))
                .andExpect(jsonPath("$.total.revenue").value(570_000))
                .andExpect(jsonPath("$.total.grossMargin").value(190_000));
        report(ownerToken, "/gross-margin").andExpect(jsonPath("$.groupBy").value("STORE"))
                .andExpect(jsonPath("$.rows[*].name", contains("Gia Lâm")));
        report(ownerToken, "/gross-margin?groupBy=CATEGORY&productId=" + oil)
                .andExpect(jsonPath("$.rows[*].name", contains("Phanh")))
                .andExpect(jsonPath("$.total.revenue").value(170_000));
        // A category two levels above the parts' category still takes their sales.
        long oilCategory = id("SELECT category_id FROM product WHERE id = ?", oil);
        long top = id("INSERT INTO part_category (category_name, vehicle_type) VALUES ('Bảo dưỡng', 'MOTORCYCLE') "
                + "RETURNING id");
        long middle = id("INSERT INTO part_category (category_name, vehicle_type, parent_id) "
                + "VALUES ('Dầu nhớt', 'MOTORCYCLE', ?) RETURNING id", top);
        jdbc.update("UPDATE part_category SET parent_id = ? WHERE id = ?", middle, oilCategory);
        report(ownerToken, "/gross-margin?groupBy=PRODUCT&categoryId=" + top)
                .andExpect(jsonPath("$.rows[*].code", contains("MA-PHANH-01", "NHOT-01")))
                .andExpect(jsonPath("$.total.revenue").value(570_000));
        report(ownerToken, "/gross-margin?categoryId=999999").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MSG61"));
        report(managerToken, "/gross-margin").andExpect(status().isForbidden());
    }

    /** HKD item 6a: every document with its tax, the stock sheets matching the movements as UC-88 counts them. */
    @Test
    void theAccountantGetsAWorkbookOfEightSheetsWithTheTaxOfEachDocument() throws Exception {
        long correction = id("SELECT id FROM adjustment_request WHERE adjustment_type = 'DOCUMENT_CORRECTION'");
        exportEInvoice(paidOrder, "0101234567");
        // A supplier delivery confirmed on 12/10 with its invoice, paid 6,000,000 đ in cash.
        long purchaseOrder = id("SELECT min(id) FROM purchase_order");
        long delivery = id("INSERT INTO goods_receipt_note (receipt_type, purchase_order_id, delivery_document_no, "
                + "arrived_at, status, recorded_by, submitted_at, confirmed_by, confirmed_at, supplier_invoice_number, "
                + "supplier_invoice_date, supplier_invoice_amount_before_tax, supplier_invoice_vat_rate, "
                + "supplier_invoice_vat_amount, supplier_invoice_total, supplier_payment_method) VALUES "
                + "('SUPPLIER_DELIVERY', ?, 'PX-900', '2026-10-12 09:00', 'CONFIRMED', ?, '2026-10-12 10:00', ?, "
                + "'2026-10-12 11:00', '0000456', '2026-10-12', 5555556, 8, 444444, 6000000, 'CASH') RETURNING id",
                purchaseOrder, staff.getId(), manager.getId());
        jdbc.update("INSERT INTO goods_receipt_note_line (goods_receipt_note_id, product_id, document_qty, "
                + "delivered_qty, passed_qty, excess_qty, excess_decision, unit_price) "
                + "VALUES (?, ?, 5, 6, 6, 1, 'REJECTED', 60000)", delivery, pad);
        // 2 oils sent from Gia Lâm to Long Biên on 13/10; 1 received so far.
        long period = id("SELECT inventory_period_id FROM stock_movement LIMIT 1");
        long transfer = id("INSERT INTO transfer_order (source_store_id, dest_store_id, status, created_by, "
                + "dispatched_by, dispatched_at) VALUES (?, ?, 'IN_TRANSIT', ?, ?, '2026-10-13 09:00') RETURNING id",
                store, otherStore, manager.getId(), manager.getId());
        jdbc.update("INSERT INTO transfer_order_line (transfer_order_id, product_id, planned_qty, prepared_qty, "
                + "dispatched_qty) VALUES (?, ?, 2, 2, 2)", transfer, oil);
        transferMovement(transfer, period, store, "AVAILABLE", "TRANSFER_DISPATCH", -2, "2026-10-13 09:00");
        transferMovement(transfer, period, otherStore, "IN_TRANSIT", "TRANSFER_DISPATCH", 2, "2026-10-13 09:00");
        transferMovement(transfer, period, otherStore, "IN_TRANSIT", "TRANSFER_RECEIPT", -1, "2026-10-13 11:00");
        transferMovement(transfer, period, otherStore, "AVAILABLE", "TRANSFER_RECEIPT", 1, "2026-10-13 11:00");
        // R-01: 3 oils sent on 30/09 and received in full on 02/10 leave nothing outstanding at the end of October.
        long earlier = id("INSERT INTO transfer_order (source_store_id, dest_store_id, status, created_by, "
                + "dispatched_by, dispatched_at) VALUES (?, ?, 'IN_TRANSIT', ?, ?, '2026-09-30 09:00') RETURNING id",
                store, otherStore, manager.getId(), manager.getId());
        transferMovement(earlier, period, store, "AVAILABLE", "TRANSFER_DISPATCH", -3, "2026-09-30 09:00");
        transferMovement(earlier, period, otherStore, "IN_TRANSIT", "TRANSFER_DISPATCH", 3, "2026-09-30 09:00");
        transferMovement(earlier, period, otherStore, "IN_TRANSIT", "TRANSFER_RECEIPT", -3, "2026-10-02 10:00");
        transferMovement(earlier, period, otherStore, "AVAILABLE", "TRANSFER_RECEIPT", 3, "2026-10-02 10:00");

        byte[] file = report(ownerToken, "/accounting-export").andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE,
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION,
                        org.hamcrest.Matchers.containsString("MotoFlow_KeToan_2026-10-01_2026-10-13.xlsx")))
                .andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook book = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            List<String> names = new ArrayList<>();
            book.forEach(sheet -> names.add(sheet.getSheetName()));
            assertThat(names).containsExactly("Doanh thu", "Bán hàng", "Mua hàng", "Nhập kho", "Xuất kho",
                    "Chuyển kho", "Thu tiền", "Chứng từ điều chỉnh");

            // Two orders of 285,000 đ and the correction of -100,000 đ.
            Sheet sold = book.getSheet("Bán hàng");
            assertThat(sold.getLastRowNum()).isEqualTo(2 + 3 + 1);
            // HKD item 2a: the VAT stays internal, so the sales sheet has no VAT columns.
            List<String> soldHeaders = new ArrayList<>();
            sold.getRow(2).forEach(cell -> soldHeaders.add(cell.getStringCellValue()));
            assertThat(soldHeaders).doesNotContain("Tỷ lệ GTGT (%)", "Tiền GTGT").contains("Cọc khách mất");
            assertThat(text(sold, 3, 3)).isEqualTo("Đơn #" + paidOrder);
            // E-invoice export (PM 08/12): whether the order was exported, and the buyer's tax code; no number.
            assertThat(text(sold, 2, 5)).isEqualTo("Đã xuất HĐĐT");
            assertThat(text(sold, 3, 5)).isEqualTo("Có");
            assertThat(text(sold, 3, 7)).isEqualTo("0101234567");
            assertThat(text(sold, 4, 5)).isEqualTo("Chưa");
            assertThat(number(sold, 3, 9)).isEqualTo(285_000);
            assertThat(text(sold, 5, 3)).isEqualTo("Điều chỉnh #" + correction);
            assertThat(text(sold, 5, 4)).isEqualTo("#" + paidOrder);
            assertThat(number(sold, 5, 9)).isEqualTo(-100_000);
            // The orders and corrections add up to "Doanh thu" + "Điều chỉnh doanh thu".
            assertThat(text(sold, 6, 0)).isEqualTo("Tổng");
            assertThat(number(sold, 6, 9)).isEqualTo(570_000 - 100_000);
            Sheet revenue = book.getSheet("Doanh thu");
            int revenueTotal = 3 + 13;
            assertThat(number(revenue, revenueTotal, 2) + number(revenue, revenueTotal, 8))
                    .isEqualTo(number(sold, 6, 9));

            Sheet bought = book.getSheet("Mua hàng");
            assertThat(text(bought, 3, 0)).isEqualTo("#" + delivery);
            assertThat(text(bought, 3, 7)).isEqualTo("0000456");
            assertThat(number(bought, 3, 10)).isEqualTo(8);
            assertThat(number(bought, 3, 12)).isEqualTo(6_000_000);
            assertThat(text(bought, 3, 14)).isEqualTo("Có");
            // Passed 6 less the rejected excess, at 60,000 đ.
            assertThat(number(bought, 3, 15)).isEqualTo(300_000);

            // The stock sheets add up to the movements of their types in the period.
            assertThat(number(lastRow(book.getSheet("Nhập kho")), 8)).isEqualTo(movedIn("'RECEIPT_CONFIRMED', "
                    + "'EXCESS_ACCEPTED', 'EXCESS_REJECTED', 'DAMAGED_TO_VARIANT', 'WRONG_ITEM_RECLASSIFIED'"));
            Sheet issued = book.getSheet("Xuất kho");
            assertThat(number(lastRow(issued), 8)).isEqualTo(-movedIn("'SALE_ISSUE', 'SUPPLIER_RETURN'"))
                    .isEqualTo(6);
            assertThat(number(lastRow(issued), 9)).isEqualTo(2 * (2 * 60_000 + 70_000));
            assertThat(number(lastRow(issued), 11)).isEqualTo(570_000);
            assertThat(text(issued, 3, 2)).isEqualTo("Bán hàng");
            assertThat(text(issued, 2, 4)).isEqualTo("Hóa đơn NCC");
            List<String> issuedHeaders = new ArrayList<>();
            issued.getRow(2).forEach(cell -> issuedHeaders.add(cell.getStringCellValue()));
            assertThat(issuedHeaders).doesNotContain("Tỷ lệ GTGT (%)").contains("SKU", "Thành tiền bán");

            Sheet moved = book.getSheet("Chuyển kho");
            // The order of 30/09: received in October, dispatched before it, nothing outstanding (R-01).
            assertThat(text(moved, 3, 0)).isEqualTo("#" + earlier);
            assertThat(number(moved, 3, 8)).isEqualTo(0);
            assertThat(number(moved, 3, 9)).isEqualTo(3);
            assertThat(number(moved, 3, 11)).isEqualTo(0);
            assertThat(number(moved, 3, 12)).isEqualTo(0);
            assertThat(text(moved, 4, 0)).isEqualTo("#" + transfer);
            assertThat(text(moved, 4, 1)).isEqualTo("Gia Lâm");
            assertThat(text(moved, 4, 2)).isEqualTo("Long Biên");
            assertThat(number(moved, 4, 8)).isEqualTo(2);
            assertThat(number(moved, 4, 9)).isEqualTo(1);
            assertThat(number(moved, 4, 11)).isEqualTo(1);
            assertThat(number(moved, 4, 12)).isEqualTo(140_000);
            assertThat(text(moved, 4, 13)).isEqualTo("Không lập hóa đơn, không tính thuế – chuyển kho nội bộ");
            assertThat(text(moved, 2, 11)).isEqualTo("Còn lệch cuối kỳ");

            assertThat(book.getSheet("Thu tiền").getLastRowNum()).isEqualTo(2 + 2);
            assertThat(book.getSheet("Chứng từ điều chỉnh").getLastRowNum()).isEqualTo(2 + 2);
            assertThat(revenue.getRow(3 + 12).getCell(2).getNumericCellValue()).isEqualTo(570_000);
            assertThat(revenue.getRow(3 + 13).getCell(15).getNumericCellValue()).isEqualTo(85_000);
            assertThat(revenue.getRow(3 + 13).getCell(16).getNumericCellValue()).isEqualTo(285_000);
        }
        report(managerToken, "/accounting-export").andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------------------------------------------------

    @Test
    void aCorrectedDebtPaymentKeepsItsRecordedCollectionAndOnlyItsNewSplitCounts() throws Exception {
        // 150,000 đ paid on the 200,000 đ debt at 10:00, corrected to 100,000 đ at 13:00 (BR-71: the first
        // allocation is reversed and 100,000 allocated again).
        long debt = id("SELECT id FROM receivable WHERE store_id = ?", store);
        long payment = id("INSERT INTO payment (payment_type, amount, payment_method, status, recorded_by, recorded_at, "
                + "verified_by, verified_at) VALUES ('DEBT_PAYMENT', 150000, 'CASH', 'VERIFIED', ?, "
                + "'2026-10-13 10:00', ?, '2026-10-13 10:00') RETURNING id", manager.getId(), manager.getId());
        long first = id("INSERT INTO payment_allocation (payment_id, receivable_id, allocated_amount) "
                + "VALUES (?, ?, 150000) RETURNING id", payment, debt);
        long correction = id("INSERT INTO adjustment_request (adjustment_type, store_id, payment_id, reason, status, "
                + "requested_by, submitted_at, decided_by, decided_at, applied_at) VALUES ('DOCUMENT_CORRECTION', ?, ?, "
                + "'Thu nhầm', 'APPLIED', ?, '2026-10-13 12:00', ?, '2026-10-13 13:00', '2026-10-13 13:00') RETURNING id",
                store, payment, manager.getId(), owner.getId());
        jdbc.update("INSERT INTO adjustment_amount_line (adjustment_request_id, payment_id, amount_change) "
                + "VALUES (?, ?, -50000)", correction, payment);
        jdbc.update("UPDATE payment_allocation SET reversed_by_adjustment_id = ?, reversed_at = '2026-10-13 13:00' "
                + "WHERE id = ?", correction, first);
        jdbc.update("INSERT INTO payment_allocation (payment_id, receivable_id, allocated_amount) VALUES (?, ?, 100000)",
                payment, debt);

        report(ownerToken, "/sales-collection").andExpect(status().isOk())
                .andExpect(jsonPath("$.total.debtCollected").value(150_000))
                .andExpect(jsonPath("$.total.collectionCorrections").value(-150_000))
                .andExpect(jsonPath("$.total.receivableAtEnd").value(100_000));
    }

    private long confirmedOrder() throws Exception {
        long order = createOrder(pad, 2, oil, 1);
        assign(managerToken, "PICKING", order, staff).andExpect(status().isOk());
        pick(staffToken, order, 1, pad, 2, null, oil, 1, null).andExpect(status().isOk());
        confirm(managerToken, order, 1, pad, 2, oil, 1).andExpect(status().isOk());
        return order;
    }

    private void exportEInvoice(long order, String taxCode) throws Exception {
        mvc.perform(put("/api/v1/sales-orders/" + order + "/einvoice").header(HttpHeaders.AUTHORIZATION, managerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("name", "Công ty An Phát",
                                "taxCode", taxCode, "address", "1 Lê Lợi, Hà Nội"))))
                .andExpect(status().isOk());
    }

    private void transferMovement(long transfer, long period, long storeId, String status, String type, int quantity,
                                  String at) {
        jdbc.update("INSERT INTO stock_movement (store_id, product_id, inventory_period_id, stock_status, "
                + "quantity_change, unit_cost, value, movement_type, transfer_order_id, performed_by, occurred_at) "
                + "VALUES (?, ?, ?, ?, ?, 70000, ?, ?, ?, ?, CAST(? AS TIMESTAMP))", storeId, oil, period, status,
                quantity, quantity * 70_000L, type, transfer, manager.getId(), at);
    }

    /** Net quantity of the movements of these types from 01/10 to 13/10. */
    private long movedIn(String types) {
        return jdbc.queryForObject("SELECT coalesce(sum(quantity_change), 0) FROM stock_movement "
                + "WHERE movement_type IN (" + types + ") AND occurred_at >= '2026-10-01' "
                + "AND occurred_at < '2026-10-14'", Long.class);
    }

    private static Row lastRow(Sheet sheet) {
        return sheet.getRow(sheet.getLastRowNum());
    }

    private static String text(Sheet sheet, int row, int column) {
        return sheet.getRow(row).getCell(column).getStringCellValue();
    }

    private static double number(Sheet sheet, int row, int column) {
        return sheet.getRow(row).getCell(column).getNumericCellValue();
    }

    private static double number(Row row, int column) {
        return row.getCell(column).getNumericCellValue();
    }

    private long applied(String type, Long salesOrder) {
        return id("INSERT INTO adjustment_request (adjustment_type, store_id, sales_order_id, reason, status, "
                + "requested_by, submitted_at, decided_by, decided_at, applied_at) VALUES (?, ?, ?, 'Kiểm tra', "
                + "'APPLIED', ?, '2026-10-13 12:00', ?, '2026-10-13 13:00', '2026-10-13 13:00') RETURNING id",
                type, store, salesOrder, manager.getId(), owner.getId());
    }

    private void movement(long request, long period, String status, int quantity) {
        jdbc.update("INSERT INTO stock_movement (store_id, product_id, inventory_period_id, stock_status, "
                + "quantity_change, unit_cost, value, movement_type, adjustment_request_id, performed_by, occurred_at) "
                + "VALUES (?, ?, ?, ?, ?, 60000, ?, 'ADJUSTMENT', ?, ?, '2026-10-13 13:00')", store, pad, period,
                status, quantity, quantity * 60_000L, request, owner.getId());
    }

    private ResultActions send(String path, Map<String, Object> body) throws Exception {
        return mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, managerToken)
                .contentType(MediaType.APPLICATION_JSON).content(json(body)));
    }

    private ResultActions report(String token, String path) throws Exception {
        return mvc.perform(get("/api/v1/reports" + path).header(HttpHeaders.AUTHORIZATION, token));
    }
}
