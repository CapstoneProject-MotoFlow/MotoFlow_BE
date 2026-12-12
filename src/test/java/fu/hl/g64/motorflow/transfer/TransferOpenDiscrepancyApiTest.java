package fu.hl.g64.motorflow.transfer;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import java.util.HashMap;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The order detail's openDiscrepancy follows the closing rule; hasDiscrepancy stays true once the order had one. */
class TransferOpenDiscrepancyApiTest extends TransferFlowTestData {

    @Test
    void anOrderOnTheRoadHasNoOpenDiscrepancyEvenWhenAShortCountWaitsForConfirmation() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        flags(order, false, false);

        // Staff counted 3 of 5, the Branch Manager has not confirmed: the order is still on the road.
        inspected(order, brake, 3, 0);
        view("owner", "/" + order).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IN_TRANSIT"))
                .andExpect(jsonPath("$.awaitingReceiptConfirmation").value(true));
        flags(order, false, false);
    }

    @Test
    void dispatchedAndReceivedInFullHasNoOpenDiscrepancy() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, inspected(order, brake, 5, 0)).andExpect(status().isOk());

        flags(order, false, false);
    }

    @Test
    void receivedShortAndNotSettledIsOpen() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, inspected(order, brake, 3, 0)).andExpect(status().isOk());

        flags(order, true, true);
    }

    @Test
    void noReplacementSettlesTheShortageButTheOrderStillHadADiscrepancy() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, inspected(order, brake, 3, 0)).andExpect(status().isOk());
        decide("bmlb", order, brake, "NO_REPLACEMENT", 2).andExpect(status().isOk());

        flags(order, false, true);
    }

    @Test
    void aMiscountCorrectedByTheOwnerIsNoLongerOpen() throws Exception {
        lot(source, brake, 10, 100_000, null, "A");
        long order = dispatchedOrder(brake, 5);
        confirm("bmlb", order, inspected(order, brake, 4, 1)).andExpect(status().isOk());
        flags(order, true, true);

        long caseId = jdbc.queryForObject("SELECT id FROM discrepancy_case WHERE transfer_order_id = ?", Long.class,
                order);
        miscount("owner", order, caseId, "Đếm nhầm").andExpect(status().isOk());

        flags(order, false, true);
    }

    /** The detail as the Owner sees it: openDiscrepancy and hasDiscrepancy. */
    private void flags(long order, boolean open, boolean ever) throws Exception {
        view("owner", "/" + order).andExpect(status().isOk())
                .andExpect(jsonPath("$.openDiscrepancy").value(open))
                .andExpect(jsonPath("$.hasDiscrepancy").value(ever));
    }

    private ResultActions decide(String username, long order, long product, String decision, int quantity)
            throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("productId", product, "decision", decision,
                "quantity", quantity));
        return mvc.perform(post(ORDERS + "/" + order + "/discrepancy/decisions")
                .header(HttpHeaders.AUTHORIZATION, signIn(username)).contentType(MediaType.APPLICATION_JSON)
                .content(json(body)));
    }

    private ResultActions miscount(String username, long order, long caseId, String reason) throws Exception {
        return mvc.perform(post(ORDERS + "/" + order + "/discrepancies/" + caseId + "/receiver-miscount")
                .header(HttpHeaders.AUTHORIZATION, signIn(username)).contentType(MediaType.APPLICATION_JSON)
                .content(json(Map.of("reason", reason))));
    }
}
