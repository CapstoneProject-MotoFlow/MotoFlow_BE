package fu.hl.g64.motorflow.transfer;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.support.ApiTestUsers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.ResultActions;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** UC-69: what a replenishment request's transfer orders sent for a part, against what they planned. */
class ReplenishmentDispatchedApiTest extends ApiTestUsers {

    private static final String REQUESTS = "/api/v1/replenishment-requests";

    private long request;
    private long owner;
    private long central;
    private long branch;
    private long brake;
    private long shortDispatch;

    @BeforeEach
    void setUp() {
        resetDatabaseAndClock();
        central = createStore("Kho tổng");
        jdbc.update("UPDATE store SET is_central = TRUE WHERE id = ?", central);
        branch = createStore("Long Biên");
        owner = createUser("owner", Role.OWNER, null).getId();
        createUser("bmkt", Role.BRANCH_MANAGER, central);
        long category = jdbc.queryForObject("INSERT INTO part_category (category_name, vehicle_type) "
                + "VALUES ('Phanh', 'MOTORCYCLE') RETURNING id", Long.class);
        brake = jdbc.queryForObject("INSERT INTO product (sku, part_name, category_id, base_unit, created_by) "
                + "VALUES ('MA-PHANH', 'Má phanh trước', ?, 'cái', ?) RETURNING id", Long.class, category, owner);
        request = jdbc.queryForObject("INSERT INTO replenishment_request (requesting_store_id, status, created_by) "
                + "VALUES (?, 'IN_PROGRESS', ?) RETURNING id", Long.class, branch, owner);
        jdbc.update("INSERT INTO replenishment_request_line (replenishment_request_id, product_id, requested_qty, "
                + "to_purchase_qty) VALUES (?, ?, 10, 0)", request, brake);

        // Sent short: planned 8, only 6 left the warehouse.
        shortDispatch = order(request, central, branch, "RECONCILING", owner);
        line(shortDispatch, brake, 8, 6);
        // Not dispatched yet: planned 4.
        long notDispatched = order(request, central, branch, "AWAITING_DISPATCH", owner);
        line(notDispatched, brake, 4, null);
    }

    @Test
    void plannedCountsWhatWasSentAndDispatchedCountsOnlyWhatWasSent() throws Exception {
        detail().andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].requestedQty").value(10))
                .andExpect(jsonPath("$.lines[0].plannedQty").value(10))
                .andExpect(jsonPath("$.lines[0].dispatchedQty").value(6));
    }

    @Test
    void aMakeupLineCountsForNothing() throws Exception {
        long caseId = jdbc.queryForObject("INSERT INTO discrepancy_case (source_type, transfer_order_id, product_id, "
                + "short_qty, opened_at) VALUES ('TRANSFER', ?, ?, 2, now()) RETURNING id", Long.class, shortDispatch,
                brake);
        long makeup = order(request, central, branch, "AWAITING_DISPATCH", owner);
        jdbc.update("INSERT INTO transfer_order_line (transfer_order_id, product_id, planned_qty, prepared_qty, "
                + "dispatched_qty, makeup_for_case_id) VALUES (?, ?, 3, 3, 3, ?)", makeup, brake, caseId);

        detail().andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[0].plannedQty").value(10))
                .andExpect(jsonPath("$.lines[0].dispatchedQty").value(6));
    }

    private ResultActions detail() throws Exception {
        return mvc.perform(get(REQUESTS + "/" + request).header(HttpHeaders.AUTHORIZATION, signIn("owner")));
    }

    private long order(long requestId, long from, long to, String status, long createdBy) {
        return jdbc.queryForObject("INSERT INTO transfer_order (replenishment_request_id, source_store_id, dest_store_id, "
                + "status, created_by) VALUES (?, ?, ?, ?, ?) RETURNING id", Long.class, requestId, from, to, status,
                createdBy);
    }

    private void line(long orderId, long productId, int planned, Integer dispatchedQty) {
        jdbc.update("INSERT INTO transfer_order_line (transfer_order_id, product_id, planned_qty, prepared_qty, "
                + "dispatched_qty) VALUES (?, ?, ?, ?, ?)", orderId, productId, planned, dispatchedQty, dispatchedQty);
    }
}
