package fu.hl.g64.motorflow.sales;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HKD item 2c: the seller presses "Phát hành hóa đơn" on a completed order and the simulator issues its invoice. The
 * household's tax code is 0109999999 in the tests; the clock starts on 13/10/2026.
 */
class SalesEInvoiceApiTest extends SalesOrderTestData {

    @Test
    void aSellerIssuesTheInvoiceAndItsNumberBecomesTheOrdersNumber() throws Exception {
        long order = completedOrder(pad, 2, oil, 1);   // 285,000 đ
        jdbc.update("UPDATE customer SET tax_code = '0107654321' WHERE id = ?", customer);
        String symbol = "GL-2C26M" + store;

        issue(managerToken, order, true).andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(order))
                .andExpect(jsonPath("$.provider").value("SIMULATOR"))
                .andExpect(jsonPath("$.simulated").value(true))
                .andExpect(jsonPath("$.invoiceSymbol").value(symbol))
                .andExpect(jsonPath("$.invoiceNumber").value("00000001"))
                .andExpect(jsonPath("$.taxAuthorityCode").value(startsWith("SIM-")))
                .andExpect(jsonPath("$.lookupCode").value(startsWith("SIM-")))
                .andExpect(jsonPath("$.issuedAt").value("2026-10-13T08:00:00"))
                .andExpect(jsonPath("$.issuedBy").value("Test bm"))
                .andExpect(jsonPath("$.seller.taxCode").value("0109999999"))
                .andExpect(jsonPath("$.seller.storeName").value("Gia Lâm"))
                .andExpect(jsonPath("$.buyer.name").value("Anh Tuấn"))
                .andExpect(jsonPath("$.buyer.address").value("Gia Lâm"))
                .andExpect(jsonPath("$.buyer.taxCode").value("0107654321"))
                .andExpect(jsonPath("$.lines[*].name", contains("Má phanh trước", "Nhớt 10W40")))
                .andExpect(jsonPath("$.lines[0].unit").value("cái"))
                .andExpect(jsonPath("$.lines[0].quantity").value(2))
                .andExpect(jsonPath("$.lines[0].unitPrice").value(100_000))
                .andExpect(jsonPath("$.lines[0].amount").value(200_000))
                .andExpect(jsonPath("$.total").value(285_000))
                // A household's sales invoice carries no VAT.
                .andExpect(jsonPath("$.vatRate").doesNotExist())
                .andExpect(jsonPath("$.lines[0].vatRate").doesNotExist());
        assertThat(jdbc.queryForMap("SELECT invoice_number, invoice_recorded_by FROM sales_order WHERE id = ?", order))
                .containsEntry("invoice_number", "00000001").containsEntry("invoice_recorded_by", manager.getId());

        detail(managerToken, order).andExpect(jsonPath("$.tax.invoiceNumber").value("00000001"))
                .andExpect(jsonPath("$.tax.invoiceIssued").value(true))
                .andExpect(jsonPath("$.actions.canIssueInvoice").value(false))
                .andExpect(jsonPath("$.actions.canRecordInvoice").value(false))
                .andExpect(jsonPath("$.history[0].action").value("EINVOICE_ISSUED"))
                .andExpect(jsonPath("$.history[0].actorName").value("Test bm"));
        assertThat(jdbc.queryForObject("SELECT new_data->>'invoice_symbol' || ' ' || (new_data->>'invoice_number') "
                + "FROM audit_log WHERE entity_id = ? AND action = 'SALES_ORDER_EINVOICE_ISSUED'", String.class, order))
                .isEqualTo(symbol + " 00000001");
        list(managerToken, "invoiceMissing", "true").andExpect(jsonPath("$.totalItems").value(0));

        // Once: pressing again, or typing a number over it, is refused.
        issue(ownerToken, order, false).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG378"))
                .andExpect(jsonPath("$.message").value("Đơn bán #" + order
                        + " đã có số hóa đơn, không phát hành nữa."));
        recordInvoice(ownerToken, order, "00000001").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG380"));
        recordInvoice(managerToken, order, "0000999").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG380"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sales_invoice_issue", Integer.class)).isEqualTo(1);

        // The invoice keeps the buyer as issued.
        jdbc.update("UPDATE customer SET address = 'Long Biên', tax_code = '0100000000' WHERE id = ?", customer);
        invoice(ownerToken, order).andExpect(status().isOk())
                .andExpect(jsonPath("$.invoiceNumber").value("00000001"))
                .andExpect(jsonPath("$.buyer.address").value("Gia Lâm"))
                .andExpect(jsonPath("$.buyer.taxCode").value("0107654321"));
    }

    @Test
    void numbersGoUpPerStoreAndStartAgainEachYear() throws Exception {
        long first = completedOrder(oil, 1);
        long second = completedOrder(oil, 1);
        long elsewhere = completedOrder(pad, 1);
        long nextYear = completedOrder(pad, 1);
        jdbc.update("UPDATE sales_order SET store_id = ? WHERE id = ?", otherStore, elsewhere);

        issue(managerToken, first, false).andExpect(jsonPath("$.invoiceNumber").value("00000001"))
                .andExpect(jsonPath("$.buyer").value(nullValue()));
        issue(managerToken, second, false).andExpect(jsonPath("$.invoiceNumber").value("00000002"));
        issue(ownerToken, elsewhere, false).andExpect(jsonPath("$.invoiceSymbol").value("GL-2C26M" + otherStore))
                .andExpect(jsonPath("$.invoiceNumber").value("00000001"));

        clock.set(Instant.parse("2027-01-05T01:00:00Z"));
        signInAll();
        issue(managerToken, nextYear, false).andExpect(jsonPath("$.invoiceSymbol").value("GL-2C27M" + store))
                .andExpect(jsonPath("$.invoiceNumber").value("00000001"))
                .andExpect(jsonPath("$.issuedAt").value("2027-01-05T08:00:00"));
    }

    @Test
    void twoPressesAtOnceGiveOneInvoiceAndTwoOrdersAtOnceGetTwoNumbers() throws Exception {
        long one = completedOrder(oil, 1);
        long two = completedOrder(oil, 1);
        ExecutorService executor = Executors.newFixedThreadPool(3);
        List<MvcResult> results = new ArrayList<>();
        try {
            List<Future<MvcResult>> calls = List.of(
                    executor.submit(() -> issue(managerToken, one, false).andReturn()),
                    executor.submit(() -> issue(ownerToken, one, false).andReturn()),
                    executor.submit(() -> issue(managerToken, two, false).andReturn()));
            for (Future<MvcResult> call : calls) {
                results.add(call.get(30, TimeUnit.SECONDS));
            }
        } finally {
            executor.shutdownNow();
        }
        List<Integer> statuses = results.subList(0, 2).stream().map(r -> r.getResponse().getStatus()).sorted()
                .toList();
        assertThat(statuses).containsExactly(200, 409);
        assertThat(results.get(2).getResponse().getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForList("SELECT invoice_number FROM sales_invoice_issue ORDER BY invoice_number",
                Integer.class)).containsExactly(1, 2);
        assertThat(jdbc.queryForList("SELECT invoice_number FROM sales_order WHERE id IN (?, ?) "
                + "ORDER BY invoice_number", String.class, one, two)).containsExactly("00000001", "00000002");
    }

    @Test
    void onlyASellerIssuesTheInvoiceOfACompletedOrderWithoutANumber() throws Exception {
        long open = confirmedOrder(oil, 1);
        issue(managerToken, open, false).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG373"));
        long sale = completedOrder(pad, 1);
        issue(staffToken, sale, false).andExpect(status().isForbidden());
        issue(otherManagerToken, sale, false).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MSG05"));
        invoice(otherManagerToken, sale).andExpect(status().isForbidden());
        invoice(managerToken, sale).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MSG156"));
        detail(managerToken, sale).andExpect(jsonPath("$.actions.canIssueInvoice").value(true))
                .andExpect(jsonPath("$.tax.invoiceIssued").value(nullValue()));

        // A number typed by hand stays; the order is not issued again, and the typed number can still change.
        recordInvoice(managerToken, sale, "0000123").andExpect(status().isOk());
        detail(managerToken, sale).andExpect(jsonPath("$.tax.invoiceIssued").value(false))
                .andExpect(jsonPath("$.actions.canIssueInvoice").value(false))
                .andExpect(jsonPath("$.actions.canRecordInvoice").value(true));
        issue(managerToken, sale, false).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MSG378"));
        recordInvoice(managerToken, sale, "0000124").andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sales_invoice_issue", Integer.class)).isZero();
    }

    @Test
    void aRefusedInvoiceSavesNothingAndTheBuyerIsNamedOnlyWhenAsked() throws Exception {
        long sale = completedOrder(pad, 1);
        jdbc.update("UPDATE customer SET tax_code = '12345' WHERE id = ?", customer);
        issue(managerToken, sale, true).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MSG379"))
                .andExpect(jsonPath("$.message").value("Phát hành hóa đơn cho đơn bán #" + sale
                        + " lỗi: mã số thuế người mua 12345 phải có 10 hoặc 13 chữ số."));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sales_invoice_issue", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT invoice_number FROM sales_order WHERE id = ?", String.class, sale))
                .isNull();
        // Not named: "Bán cho người tiêu dùng", whatever the customer's tax code.
        issue(managerToken, sale, false).andExpect(status().isOk())
                .andExpect(jsonPath("$.buyer").value(nullValue()))
                .andExpect(jsonPath("$.invoiceNumber").value("00000001"));

        // A walk-in customer is named as the order recorded them, without a tax code.
        long walkIn = completedOrder(oil, 1);
        jdbc.update("UPDATE sales_order SET customer_id = NULL, customer_name_snapshot = 'Chị Lan', "
                + "customer_address_snapshot = 'Đông Anh' WHERE id = ?", walkIn);
        issue(managerToken, walkIn, true).andExpect(status().isOk())
                .andExpect(jsonPath("$.buyer.name").value("Chị Lan"))
                .andExpect(jsonPath("$.buyer.address").value("Đông Anh"))
                .andExpect(jsonPath("$.buyer.taxCode").value(nullValue()));
    }

    private ResultActions issue(String token, long order, boolean buyerOnInvoice) throws Exception {
        return mvc.perform(post("/api/v1/sales-orders/" + order + "/einvoice").header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("buyerOnInvoice", buyerOnInvoice))));
    }

    private ResultActions invoice(String token, long order) throws Exception {
        return mvc.perform(get("/api/v1/sales-orders/" + order + "/einvoice").header(HttpHeaders.AUTHORIZATION, token));
    }
}
