package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.inventory.repository.StockBalanceRepository;
import fu.hl.g64.motorflow.operation.repository.WarehouseTaskRepository;
import fu.hl.g64.motorflow.operation.service.AttachmentService;
import fu.hl.g64.motorflow.operation.service.NotificationService;
import fu.hl.g64.motorflow.operation.service.WarehouseTaskService;
import fu.hl.g64.motorflow.partner.entity.Customer;
import fu.hl.g64.motorflow.partner.repository.CustomerRepository;
import fu.hl.g64.motorflow.receivable.entity.Payment;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentStatus;
import fu.hl.g64.motorflow.receivable.helper.TransactionReferences;
import fu.hl.g64.motorflow.receivable.repository.PaymentRepository;
import fu.hl.g64.motorflow.receivable.repository.ReceivableRepository;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.SalesOrderLine;
import fu.hl.g64.motorflow.sales.helper.OrderCollections;
import fu.hl.g64.motorflow.sales.helper.OrderDeposits;
import fu.hl.g64.motorflow.sales.helper.OrderEInvoices;
import fu.hl.g64.motorflow.sales.helper.OrderPricing;
import fu.hl.g64.motorflow.sales.helper.PickingGuide;
import fu.hl.g64.motorflow.sales.helper.SalesOrderHistory;
import fu.hl.g64.motorflow.sales.helper.WaitingOrderReadiness;
import fu.hl.g64.motorflow.sales.repository.SalesOrderLineRepository;
import fu.hl.g64.motorflow.sales.repository.SalesOrderRepository;
import fu.hl.g64.motorflow.sales.service.impl.SalesOrderServiceImpl;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.Store;
import fu.hl.g64.motorflow.store.entity.enums.StoreStatus;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.CLOCK;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.product;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.store;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

/**
 * Report 5.1 sheet base for SalesOrderServiceImpl (clock 2026-11-27 10:00).
 * Stores 2 and 3 ACTIVE; actors Owner 1, BM 21 (store 2), BM 31 (store 3); parts P1, P2, P3 (DISCONTINUED), P4
 * (ACTIVE, no retail price); customers C1 (not credit eligible) and C2 (credit ELIGIBLE).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
abstract class SalesOrderSheetUnitTestBase {

    static final long P1 = 1, P2 = 2, P3 = 3, P4 = 4;
    static final long C1 = 1, C2 = 2;

    @Mock SalesOrderRepository orders;
    @Mock SalesOrderLineRepository orderLines;
    @Mock ProductRepository products;
    @Mock CustomerRepository customers;
    @Mock StoreRepository stores;
    @Mock UserAccountRepository users;
    @Mock AuditLogRepository auditLog;
    @Mock WarehouseTaskRepository tasks;
    @Mock WarehouseTaskService warehouseTasks;
    @Mock NotificationService notifications;
    @Mock OrderPricing pricing;
    @Mock PickingGuide guide;
    @Mock StockBalanceRepository balances;
    @Mock OrderCollections collections;
    @Mock ReceivableRepository receivables;
    @Mock AttachmentService attachments;
    @Mock PaymentRepository payments;
    @Mock PlatformTransactionManager transactionManager;
    @Mock WaitingOrderReadiness readiness;
    @Mock OrderEInvoices einvoices;

    SalesOrderServiceImpl service;
    final AuthenticatedUser owner = auth(1, Role.OWNER, null);
    final AuthenticatedUser manager2 = auth(21, Role.BRANCH_MANAGER, 2L);
    final AuthenticatedUser manager3 = auth(31, Role.BRANCH_MANAGER, 3L);

    Store store2, store3;
    final Map<Long, Product> parts = new HashMap<>();
    final Map<Long, Long> retailPrices = new HashMap<>();
    final Map<Long, Integer> sellable = new HashMap<>();
    BigDecimal threshold = new BigDecimal("20");
    BigDecimal margin = new BigDecimal("10");

    final Map<Long, SalesOrder> saved = new LinkedHashMap<>();
    final List<SalesOrderLine> lines = new ArrayList<>();
    final List<AuditLog> history = new ArrayList<>();
    final List<Payment> paid = new ArrayList<>();
    long nextOrder = 10, nextLine = 100, nextLog = 1, nextPayment = 700;

    @BeforeEach
    void baseData() {
        OrderDeposits deposits = new OrderDeposits(orders, auditLog, CLOCK);
        OrderCollections realCollections = new OrderCollections(payments);
        service = new SalesOrderServiceImpl(orders, orderLines, products, customers, stores, users, auditLog, tasks,
                warehouseTasks, notifications, pricing, guide, balances, collections, receivables, attachments,
                deposits, new TransactionReferences(payments, transactionManager), readiness,
                einvoices, CLOCK);
        when(einvoices.corrections(any())).thenReturn(new OrderEInvoices.Corrections(false, false));

        store2 = with(store(2, StoreStatus.ACTIVE, false), "storeName", "Kho A");
        store3 = with(store(3, StoreStatus.ACTIVE, false), "storeName", "Kho B");

        part(P1, "P1", ProductStatus.ACTIVE, 100_000L, new BigDecimal("70000"));
        part(P2, "P2", ProductStatus.ACTIVE, 50_000L, new BigDecimal("30000"));
        part(P3, "P3", ProductStatus.DISCONTINUED, 40_000L, null);
        part(P4, "P4", ProductStatus.ACTIVE, null, null);
        sellable.put(P1, 5);
        sellable.put(P2, 5);
        sellable.put(P3, 5);
        sellable.put(P4, 5);

        Customer c1 = withId(Customer.create("C1", "0901000001", "Ha Noi", null, 1L, NOW.minusMonths(3)), C1);
        Customer c2 = withId(Customer.create("C2", "0901000002", "Ha Noi", null, 1L, NOW.minusMonths(3)), C2);
        c2.grantCredit(NOW.minusMonths(2));

        when(stores.findById(anyLong())).thenReturn(Optional.empty());
        when(stores.findById(2L)).thenAnswer(inv -> Optional.of(store2));
        when(stores.findById(3L)).thenAnswer(inv -> Optional.of(store3));
        when(customers.findById(anyLong())).thenReturn(Optional.empty());
        when(customers.findById(C1)).thenReturn(Optional.of(c1));
        when(customers.findById(C2)).thenReturn(Optional.of(c2));

        when(products.findAllById(any())).thenAnswer(inv -> {
            List<Product> found = new ArrayList<>();
            inv.<Iterable<Long>>getArgument(0).forEach(id -> {
                if (parts.containsKey(id)) {
                    found.add(parts.get(id));
                }
            });
            return found;
        });
        when(pricing.retailPrices(anyCollection(), any())).thenAnswer(inv -> {
            Map<Long, Long> found = new HashMap<>();
            inv.<Collection<Long>>getArgument(0).forEach(id -> {
                if (retailPrices.containsKey(id)) {
                    found.put(id, retailPrices.get(id));
                }
            });
            return found;
        });
        when(pricing.discountThreshold(any())).thenAnswer(inv -> threshold);
        when(pricing.minimumMargin(any())).thenAnswer(inv -> margin);
        when(guide.parts(anyLong(), anyCollection(), any())).thenAnswer(this::stock);
        when(guide.parts(anyLong(), anyCollection(), any(), any())).thenAnswer(this::stock);

        when(payments.findBySalesOrderIdOrderByRecordedAtAscIdAsc(anyLong())).thenAnswer(inv -> paid.stream()
                .filter(row -> Objects.equals(row.getSalesOrderId(), inv.getArgument(0))).toList());
        when(payments.sumCorrections(any())).thenReturn(List.of());
        when(payments.findByTransactionReference(anyString())).thenAnswer(inv -> paid.stream()
                .filter(row -> inv.getArgument(0).equals(row.getTransactionReference())
                        && row.getStatus() != PaymentStatus.REJECTED).toList());
        when(payments.saveAndFlush(any())).thenAnswer(inv -> {
            Payment row = inv.getArgument(0);
            if (row.getId() == null) {
                withId(row, nextPayment++);
            }
            paid.add(row);
            return row;
        });
        when(collections.of(any(SalesOrder.class))).thenAnswer(inv -> realCollections.of(inv.getArgument(0)));

        when(orders.save(any())).thenAnswer(inv -> {
            SalesOrder order = inv.getArgument(0);
            if (order.getId() == null) {
                withId(order, nextOrder++);
            }
            saved.put(order.getId(), order);
            return order;
        });
        when(orders.findByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(saved.get(
                inv.<Long>getArgument(0))));
        when(orders.sumDepositAppliedFrom(anyLong())).thenAnswer(inv -> {
            long id = inv.<Long>getArgument(0);
            return Optional.ofNullable(saved.get(id)).map(SalesOrder::getDepositAppliedAmount).orElse(0L)
                    + saved.values().stream().filter(child -> Objects.equals(child.getSplitFromOrderId(), id)
                            && child.getDepositExpiresOn() == null)
                    .mapToLong(SalesOrder::getDepositAppliedAmount).sum();
        });
        when(orderLines.saveAll(any())).thenAnswer(inv -> {
            List<SalesOrderLine> added = new ArrayList<>();
            inv.<Iterable<SalesOrderLine>>getArgument(0).forEach(line -> {
                if (line.getId() == null) {
                    withId(line, nextLine++);
                }
                lines.add(line);
                added.add(line);
            });
            return added;
        });
        when(orderLines.findBySalesOrderIdOrderByLineNoAsc(anyLong())).thenAnswer(inv -> lines.stream()
                .filter(line -> line.getSalesOrderId() == inv.<Long>getArgument(0))
                .sorted(Comparator.comparing(SalesOrderLine::getLineNo)).toList());
        doAnswer(inv -> lines.remove(inv.<SalesOrderLine>getArgument(0))).when(orderLines).delete(any());
        doAnswer(inv -> {
            inv.<Iterable<SalesOrderLine>>getArgument(0).forEach(lines::remove);
            return null;
        }).when(orderLines).deleteAllInBatch(any());
        when(auditLog.save(any())).thenAnswer(inv -> {
            AuditLog step = withId(inv.<AuditLog>getArgument(0), nextLog++);
            history.add(step);
            return step;
        });
        when(auditLog.findByEntityTypeAndEntityIdAndActionInOrderByOccurredAtDescIdDesc(anyString(), anyLong(),
                anyList())).thenAnswer(inv -> history.stream()
                .filter(step -> step.getEntityType().equals(inv.getArgument(0))
                        && step.getEntityId().equals(inv.getArgument(1))
                        && inv.<List<String>>getArgument(2).contains(step.getAction()))
                .sorted(Comparator.comparing(AuditLog::getOccurredAt).thenComparing(AuditLog::getId).reversed())
                .toList());
        when(tasks.findHistory(any(), anyLong())).thenReturn(List.of());
        when(receivables.findWithRemainingBySalesOrderId(anyLong())).thenReturn(List.of());
        when(users.findAllById(any())).thenReturn(List.of());
        when(attachments.list(any(), anyLong())).thenReturn(List.of());
    }

    private void part(long id, String sku, ProductStatus status, Long retailPrice, BigDecimal avgCost) {
        Product p = product(id, sku, status);
        if (avgCost != null) {
            with(p, "movingAvgCost", avgCost);
        }
        parts.put(id, p);
        if (retailPrice != null) {
            retailPrices.put(id, retailPrice);
        }
    }

    private Map<Long, PickingGuide.Part> stock(InvocationOnMock inv) {
        Map<Long, PickingGuide.Part> found = new HashMap<>();
        inv.<Collection<Long>>getArgument(1).forEach(id -> found.put(id, new PickingGuide.Part(
                sellable.getOrDefault(id, 0), 0, null, null, List.of(), List.of())));
        return found;
    }

    SalesOrder registerOrder(SalesOrder order, List<SalesOrderLine> orderLinesList) {
        saved.put(order.getId(), order);
        lines.addAll(orderLinesList);
        history.add(withId(AuditLog.record(SalesOrderHistory.ENTITY, order.getId(), SalesOrderHistory.CREATED, 21L,
                null, null, SalesOrderHistory.snapshot(1, null, order, orderLinesList), NOW.minusHours(2)), nextLog++));
        return order;
    }

    List<SalesOrder> others(long id) {
        return saved.values().stream().filter(order -> order.getId() != id).toList();
    }

    List<SalesOrderLine> linesOf(long orderId) {
        return lines.stream().filter(line -> line.getSalesOrderId() == orderId).toList();
    }
}
