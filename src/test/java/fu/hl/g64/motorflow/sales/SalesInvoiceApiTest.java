package fu.hl.g64.motorflow.sales;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** HKD item 2a: the seller enters the number of the invoice issued for a completed order. */
class SalesInvoiceApiTest extends SalesOrderTestData {

    @Test
    void onlyASellerOfTheStoreEntersTheNumberOfACompletedOrder() throws Exception {
        long open = confirmedOrder(oil, 1);
        recordInvoice(managerToken, open, "0000001")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MSG373"))
                .andExpect(jsonPath("$.message").value("Đơn bán #" + open
                        + " chưa hoàn tất nên chưa ghi số hóa đơn được."));
        // Another store learns nothing of the order, completed or not.
        recordInvoice(otherManagerToken, open, "0000001")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));

        long sale = completedOrder(pad, 1);
        recordInvoice(staffToken, sale, "0000001")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        recordInvoice(otherManagerToken, sale, "0000001")
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("MSG05"));
        recordInvoice(managerToken, sale + 100, "0000001")
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG156"));
        recordInvoice(managerToken, sale, " ").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.invoiceNumber").value("Vui lòng nhập số hóa đơn."));
        recordInvoice(managerToken, sale, "1".repeat(21)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.invoiceNumber").value("Số hóa đơn tối đa 20 ký tự."));
        assertThat(invoiceNumber(sale)).isNull();

        recordInvoice(managerToken, sale, " 0000001 ").andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(sale))
                .andExpect(jsonPath("$.invoiceNumber").value("0000001"))
                .andExpect(jsonPath("$.recordedBy").value("Test bm"))
                .andExpect(jsonPath("$.recordedAt").isNotEmpty())
                .andExpect(jsonPath("$.warning").value(nullValue()));
        detail(managerToken, sale).andExpect(jsonPath("$.tax.invoiceNumber").value("0000001"))
                .andExpect(jsonPath("$.tax.invoiceRecordedById").value(manager.getId()))
                .andExpect(jsonPath("$.tax.invoiceRecordedBy").value("Test bm"))
                .andExpect(jsonPath("$.tax.invoiceRecordedAt").isNotEmpty());

        // The Owner corrects it; sending the number already saved changes nothing.
        recordInvoice(ownerToken, sale, "0000002").andExpect(status().isOk())
                .andExpect(jsonPath("$.invoiceNumber").value("0000002"))
                .andExpect(jsonPath("$.recordedBy").value("Test owner"));
        recordInvoice(managerToken, sale, "0000002").andExpect(status().isOk())
                .andExpect(jsonPath("$.recordedBy").value("Test owner"));
        assertThat(jdbc.queryForList("SELECT coalesce(old_data->>'invoice_number', '-') || '>' "
                + "|| (new_data->>'invoice_number') || ':' || actor_id FROM audit_log WHERE entity_type = 'SALES_ORDER' "
                + "AND entity_id = ? AND action = 'SALES_ORDER_INVOICE_NUMBER_SET' ORDER BY id", String.class, sale))
                .containsExactly("->0000001:" + manager.getId(), "0000001>0000002:" + owner.getId());
        // Both entries are steps of the order's history, newest first.
        detail(managerToken, sale).andExpect(jsonPath("$.history[0].action").value("INVOICE_NUMBER_SET"))
                .andExpect(jsonPath("$.history[0].actorName").value("Test owner"))
                .andExpect(jsonPath("$.history[1].action").value("INVOICE_NUMBER_SET"))
                .andExpect(jsonPath("$.history[2].action").value("COMPLETED"));
    }

    @Test
    void aNumberTheStoreUsedThatYearIsSavedWithAWarning() throws Exception {
        long first = completedOrder(oil, 1);
        long second = completedOrder(oil, 1);
        long third = completedOrder(oil, 1);
        recordInvoice(managerToken, first, "0000007").andExpect(status().isOk())
                .andExpect(jsonPath("$.warning").value(nullValue()));

        recordInvoice(managerToken, second, "0000007").andExpect(status().isOk())
                .andExpect(jsonPath("$.invoiceNumber").value("0000007"))
                .andExpect(jsonPath("$.warning").value("Số hóa đơn 0000007 đã ghi cho đơn bán #" + first
                        + " của cửa hàng này trong năm 2026. Đã lưu; kiểm tra lại nếu gõ nhầm."));
        assertThat(invoiceNumber(second)).isEqualTo("0000007");

        // Another store, or the same store in another year, may carry the same number.
        jdbc.update("UPDATE sales_order SET store_id = ? WHERE id = ?", otherStore, second);
        jdbc.update("UPDATE sales_order SET completed_at = '2025-12-31 23:59' WHERE id = ?", first);
        recordInvoice(managerToken, third, "0000007").andExpect(status().isOk())
                .andExpect(jsonPath("$.warning").value(nullValue()));
        assertThat(invoiceNumber(third)).isEqualTo("0000007");
    }

    private String invoiceNumber(long order) {
        return jdbc.queryForObject("SELECT invoice_number FROM sales_order WHERE id = ?", String.class, order);
    }
}
