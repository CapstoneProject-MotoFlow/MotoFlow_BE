package fu.hl.g64.motorflow.receiving;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HKD item 5: the supplier's invoice of a delivery of the Honda PO to Gia Lâm (10 pads at 120,000 đ, VAT included).
 * The clock is 13/10/2026; invoices are required from 01/01/2026 in the tests.
 */
class SupplierInvoiceApiTest extends GoodsReceiptTestData {

    @Test
    void theStoresBranchManagerRecordsTheInvoiceAndItChangesNoCost() throws Exception {
        long grn = receive("PX-001");
        recordInvoice(staffToken, grn, invoice("0000123", 1_111_111L, "8", 88_889L, 1_200_000, "BANK_TRANSFER"))
                .andExpect(status().isForbidden());
        recordInvoice(otherManagerToken, grn, invoice("0000123", null, null, null, 1_200_000, "BANK_TRANSFER"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        recordInvoice(managerToken, grn + 100, invoice("0000123", null, null, null, 1_200_000, "BANK_TRANSFER"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG132"));

        // The invoice came with the goods: recorded before the inspection, with nothing to compare yet.
        recordInvoice(managerToken, grn, invoice(" 0000123 ", 1_111_111L, "8", 88_889L, 1_200_000,
                "BANK_TRANSFER")).andExpect(status().isOk())
                .andExpect(jsonPath("$.warnings", hasSize(0)))
                .andExpect(jsonPath("$.receipt.status").value("AWAITING_INSPECTION"))
                .andExpect(jsonPath("$.receipt.supplierInvoice.number").value("0000123"))
                .andExpect(jsonPath("$.receipt.supplierInvoice.date").value("2026-10-13"))
                .andExpect(jsonPath("$.receipt.supplierInvoice.amountBeforeTax").value(1_111_111))
                .andExpect(jsonPath("$.receipt.supplierInvoice.vatRate").value(8.0))
                .andExpect(jsonPath("$.receipt.supplierInvoice.vatAmount").value(88_889))
                .andExpect(jsonPath("$.receipt.supplierInvoice.total").value(1_200_000))
                .andExpect(jsonPath("$.receipt.supplierInvoice.paymentMethod").value("BANK_TRANSFER"))
                .andExpect(jsonPath("$.receipt.canRecordSupplierInvoice").value(true))
                // BR-72: the Branch Manager still sees no purchase price.
                .andExpect(jsonPath("$.receipt.lines[*].unitPrice", everyItem(nullValue())));
        receipts(managerToken).andExpect(jsonPath("$.items[0].supplierInvoiceNumber").value("0000123"));

        assign(grn, manager);
        record(managerToken, grn, findings(counted(lineOf(grn, pad), 10, 10, 0, 0))).andExpect(status().isOk());
        confirm(managerToken, grn).andExpect(status().isOk());
        long movements = jdbc.queryForObject("SELECT count(*) FROM stock_movement", Long.class);

        // The Owner corrects it after the confirmation: the figures disagree, it is saved all the same.
        recordInvoice(ownerToken, grn, invoice("0000124", 1_000_000L, "8", 80_000L, 1_100_000, "BANK_TRANSFER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warnings[*].code", contains("MSG375", "MSG376")))
                .andExpect(jsonPath("$.warnings[0].message").value("Tiền hàng 1.000.000 đ cộng tiền thuế 80.000 đ "
                        + "khác tổng thanh toán 1.100.000 đ trên hóa đơn. Đã lưu; kiểm tra lại nếu gõ nhầm."))
                .andExpect(jsonPath("$.receipt.supplierInvoice.number").value("0000124"))
                .andExpect(jsonPath("$.receipt.lines[0].unitPrice").value(120_000));
        // 5,000,000 đ or more in cash: not a deductible cost (NĐ 68 Điều 6.1).
        recordInvoice(ownerToken, grn, invoice("0000124", null, null, null, 5_000_000, "CASH"))
                .andExpect(jsonPath("$.warnings[*].code", contains("MSG376", "MSG377")));
        // What matches the delivery (10 × 120,000) and is paid by transfer raises nothing.
        recordInvoice(managerToken, grn, invoice("0000124", 1_111_111L, "8", 88_889L, 1_200_000, "BANK_TRANSFER"))
                .andExpect(jsonPath("$.warnings", hasSize(0)));
        // The same invoice again changes nothing.
        recordInvoice(managerToken, grn, invoice("0000124", 1_111_111L, "8.00", 88_889L, 1_200_000,
                "BANK_TRANSFER")).andExpect(status().isOk());

        assertThat(jdbc.queryForList("SELECT coalesce(old_data->>'supplier_invoice_number', '-') || '>' "
                + "|| (new_data->>'supplier_invoice_number') || ':' || (new_data->>'supplier_invoice_total') || ':' "
                + "|| actor_id FROM audit_log WHERE entity_type = 'GOODS_RECEIPT_NOTE' AND entity_id = ? "
                + "AND action = 'SUPPLIER_INVOICE_SET' ORDER BY id", String.class, grn)).containsExactly(
                "->0000123:1200000:" + manager.getId(), "0000123>0000124:1100000:" + owner.getId(),
                "0000124>0000124:5000000:" + owner.getId(), "0000124>0000124:1200000:" + manager.getId());
        // The cost was fixed at the confirmation with the PO price, VAT included.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM stock_movement", Long.class)).isEqualTo(movements);
        assertThat(jdbc.queryForObject("SELECT purchase_unit_price FROM lot WHERE goods_receipt_note_line_id = ?",
                Long.class, lineOf(grn, pad))).isEqualTo(120_000L);
    }

    /** Review 07/12 (R-02): the amount of a delivery is not final while its excess waits for the Owner. */
    @Test
    void theDeliveryAmountIsComparedOnlyOnceTheExcessIsDecided() throws Exception {
        long grn = receive("PX-001");
        assign(grn, manager);
        // 12 pads for the 10 ordered: 2 in excess wait for the Owner.
        record(managerToken, grn, findings(counted(lineOf(grn, pad), 12, 12, 0, 0))).andExpect(status().isOk());
        confirm(managerToken, grn).andExpect(status().isOk());

        // The supplier invoiced the 12 pads: no MSG376 while the excess waits.
        recordInvoice(managerToken, grn, invoice("0000123", null, null, null, 1_440_000, "BANK_TRANSFER"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.warnings", hasSize(0)));
        // The Owner accepts the excess: the invoice matches the delivery.
        decide(ownerToken, grn, lineOf(grn, pad), "ACCEPTED").andExpect(status().isOk());
        recordInvoice(managerToken, grn, invoice("0000124", null, null, null, 1_440_000, "BANK_TRANSFER"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.warnings", hasSize(0)));
        // An invoice for the 10 pads only does not.
        recordInvoice(managerToken, grn, invoice("0000124", null, null, null, 1_200_000, "BANK_TRANSFER"))
                .andExpect(jsonPath("$.warnings[*].code", contains("MSG376")));
    }

    @Test
    void anInvoiceNeedsItsNumberDateTotalAndPaymentButNotItsBreakdown() throws Exception {
        long grn = receive("PX-001");
        recordInvoice(managerToken, grn, invoice(" ", null, null, null, 1_200_000, "CASH"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.invoiceNumber").value("Vui lòng nhập số hóa đơn."));
        recordInvoice(managerToken, grn, invoice("1".repeat(21), null, null, null, 1_200_000, "CASH"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.invoiceNumber").value("Số hóa đơn tối đa 20 ký tự."));
        recordInvoice(managerToken, grn, invoice("0000123", 1_000_000L, "7", 70_000L, 1_070_000, "CASH"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.vatRateAllowed").value("Thuế suất chỉ là 0, 5, 8 hoặc 10%."));
        Map<String, Object> incomplete = invoice("0000123", null, null, null, 1_200_000, "CASH");
        incomplete.remove("total");
        incomplete.remove("paymentMethod");
        incomplete.remove("invoiceDate");
        recordInvoice(managerToken, grn, incomplete).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.total").value("Vui lòng nhập tổng tiền thanh toán."))
                .andExpect(jsonPath("$.fieldErrors.paymentMethod").value("Vui lòng chọn hình thức thanh toán."))
                .andExpect(jsonPath("$.fieldErrors.invoiceDate").value("Vui lòng nhập ngày hóa đơn."));
        assertThat(jdbc.queryForObject("SELECT supplier_invoice_number FROM goods_receipt_note WHERE id = ?",
                String.class, grn)).isNull();

        // Several rates on one invoice (or a seller household's sales invoice): no rate, the VAT if printed.
        recordInvoice(managerToken, grn, invoice("0000123", null, null, 90_000L, 1_200_000, "BANK_TRANSFER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.receipt.supplierInvoice.vatRate").value(nullValue()))
                .andExpect(jsonPath("$.receipt.supplierInvoice.vatAmount").value(90_000));

        // The database keeps the invoice whole.
        assertThatThrownBy(() -> jdbc.update("UPDATE goods_receipt_note SET supplier_invoice_total = NULL "
                + "WHERE id = ?", grn)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE goods_receipt_note SET supplier_invoice_vat_rate = 7 "
                + "WHERE id = ?", grn)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void invoiceMissingListsTheConfirmedDeliveriesWithoutAnInvoice() throws Exception {
        long without = confirmed("PX-001", 3);
        long earlier = confirmed("PX-002", 3);
        long withInvoice = confirmed("PX-003", 2);
        long beforeRule = confirmed("PX-004", 1);
        receive("PX-005");
        recordInvoice(managerToken, withInvoice, invoice("0000123", null, null, null, 240_000, "CASH"))
                .andExpect(status().isOk());
        jdbc.update("UPDATE goods_receipt_note SET confirmed_at = '2026-10-12 15:00' WHERE id = ?", earlier);
        jdbc.update("UPDATE goods_receipt_note SET confirmed_at = '2025-12-31 23:59' WHERE id = ?", beforeRule);

        receipts(managerToken, "invoiceMissing", "true").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", contains((int) earlier, (int) without)))
                .andExpect(jsonPath("$.items[0].confirmedAt").value("2026-10-12T15:00:00"))
                .andExpect(jsonPath("$.items[0].supplierInvoiceNumber").value(nullValue()));
        // Other filters do not narrow it; another store sees none of these.
        receipts(ownerToken, "invoiceMissing", "true", "status", "AWAITING_INSPECTION")
                .andExpect(jsonPath("$.items[*].id", contains((int) earlier, (int) without)));
        receipts(otherManagerToken, "invoiceMissing", "true").andExpect(jsonPath("$.items", hasSize(0)));
        receipts(staffToken, "invoiceMissing", "true").andExpect(status().isForbidden());
        // The usual list still holds them all, the one waiting too.
        receipts(managerToken).andExpect(jsonPath("$.totalItems").value(5));
    }

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** A delivery of {@code pads} pads, inspected and confirmed by the Branch Manager of Gia Lâm. */
    private long confirmed(String documentNo, int pads) throws Exception {
        long grn = receive(documentNo);
        assign(grn, manager);
        record(managerToken, grn, findings(counted(lineOf(grn, pad), pads, pads, 0, 0))).andExpect(status().isOk());
        confirm(managerToken, grn).andExpect(status().isOk());
        return grn;
    }

    private static Map<String, Object> invoice(String number, Long beforeTax, String vatRate, Long vat, long total,
                                               String paymentMethod) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("invoiceNumber", number);
        body.put("invoiceDate", TODAY.toString());
        body.put("amountBeforeTax", beforeTax);
        body.put("vatRate", vatRate == null ? null : new BigDecimal(vatRate));
        body.put("vatAmount", vat);
        body.put("total", total);
        body.put("paymentMethod", paymentMethod);
        return body;
    }

    private ResultActions recordInvoice(String token, long receipt, Map<String, Object> body) throws Exception {
        return mvc.perform(put("/api/v1/goods-receipt-notes/" + receipt + "/supplier-invoice")
                .header(HttpHeaders.AUTHORIZATION, token).contentType(MediaType.APPLICATION_JSON).content(json(body)));
    }
}
