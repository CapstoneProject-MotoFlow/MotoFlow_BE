package fu.hl.g64.motorflow.sales;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Regression test for the HikariCP connection-pool starvation deadlock where 15+ concurrent commits
 * triggered {@code WaitingOrderReadiness} synchronously inside {@code afterCommit()} while still
 * holding their outer JDBC connections (pool size = 15).
 */
class WaitingOrderReadinessConcurrencyTest extends SalesOrderTestData {

    @Test
    void fifteenConcurrentCommitsDoNotDeadlockHikariPool() throws Exception {
        long hold = createOrder(pad, 8);
        String body = create(ownerToken, order(store, customer, "RETAIL", null, lines(pad, 4)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("AWAITING_STOCK"))
                .andReturn().getResponse().getContentAsString();
        long waitingOrderId = ((Number) JsonPath.read(body, "$.id")).longValue();
        waitingOrderReadiness.awaitIdle();
        assertThat(notifications(manager, "WAITING_ORDER_READY")).isZero();

        // Free 4 pads so the waiting order becomes ready right as 15 transactions commit together.
        update(managerToken, hold, 1, order(null, customer, "RETAIL", null, lines(pad, 4)))
                .andExpect(status().isOk());

        int poolSize = 15;
        CyclicBarrier allConnectionsHeld = new CyclicBarrier(poolSize);
        ExecutorService executor = Executors.newFixedThreadPool(poolSize);
        try {
            List<Future<?>> futures = new ArrayList<>(poolSize);
            for (int i = 0; i < poolSize; i++) {
                futures.add(executor.submit(() -> {
                    tx.executeWithoutResult(status -> {
                        // Force HikariCP connection acquisition before synchronizing all 15 threads.
                        jdbc.queryForObject("SELECT 1", Integer.class);
                        waitingOrderReadiness.storeChanged(store);
                        try {
                            allConnectionsHeld.await(10, TimeUnit.SECONDS);
                        } catch (Exception e) {
                            throw new IllegalStateException("Barrier failed while holding all pool connections", e);
                        }
                    });
                }));
            }
            for (Future<?> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }

        waitingOrderReadiness.awaitIdle();
        assertThat(notifications(manager, "WAITING_ORDER_READY")).isEqualTo(1);
        assertThat(notifications(owner, "WAITING_ORDER_READY")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT ready_notified_at FROM sales_order WHERE id = ?", Object.class,
                waitingOrderId)).isNotNull();
    }

    @Test
    void twentyConcurrentOrderCompletionsFinishWithoutPoolTimeout() throws Exception {
        int concurrentRequests = 20;
        long category = id("SELECT min(id) FROM part_category");
        List<Long> orderIds = new ArrayList<>(concurrentRequests);

        for (int i = 1; i <= concurrentRequests; i++) {
            long productId = part("POOL-" + i, "Phụ tùng pool " + i, category);
            long unitPrice = 50_000L + i * 1_000L;
            price(productId, unitPrice, TODAY.minusDays(12).atStartOfDay());
            lot(productId, 5, 30_000L, null);
            long orderId = confirmedOrder(productId, 1);
            jdbc.update("INSERT INTO payment (payment_type, sales_order_id, amount, payment_method, status, "
                            + "recorded_by, recorded_at, verified_by, verified_at) "
                            + "VALUES ('ORDER_PAYMENT', ?, ?, 'CASH', 'VERIFIED', ?, now(), ?, now())",
                    orderId, unitPrice, manager.getId(), manager.getId());
            orderIds.add(orderId);
        }

        CountDownLatch ready = new CountDownLatch(concurrentRequests);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(concurrentRequests);
        try {
            List<Future<MvcResult>> futures = new ArrayList<>(concurrentRequests);
            for (long orderId : orderIds) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    assertThat(go.await(10, TimeUnit.SECONDS)).isTrue();
                    return mvc.perform(post("/api/v1/sales-orders/" + orderId + "/complete")
                                    .header(HttpHeaders.AUTHORIZATION, managerToken)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(json(Map.of("version", 1))))
                            .andReturn();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();

            for (Future<MvcResult> future : futures) {
                MvcResult result = future.get(20, TimeUnit.SECONDS);
                assertThat(result.getResponse().getStatus())
                        .as(result.getResponse().getContentAsString())
                        .isEqualTo(200);
            }
        } finally {
            executor.shutdownNow();
        }

        waitingOrderReadiness.awaitIdle();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM sales_order WHERE status = 'COMPLETED'", Integer.class))
                .isEqualTo(concurrentRequests);
    }
}
