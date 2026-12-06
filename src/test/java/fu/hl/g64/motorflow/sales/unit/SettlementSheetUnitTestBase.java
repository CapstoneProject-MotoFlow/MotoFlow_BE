package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.inventory.dto.LotQuantity;
import fu.hl.g64.motorflow.inventory.dto.OutPosting;
import fu.hl.g64.motorflow.inventory.service.InventoryPostingService;
import fu.hl.g64.motorflow.operation.entity.WarehouseTask;
import fu.hl.g64.motorflow.operation.repository.WarehouseTaskRepository;
import fu.hl.g64.motorflow.operation.service.AttachmentService;
import fu.hl.g64.motorflow.operation.service.NotificationService;
import fu.hl.g64.motorflow.operation.service.WarehouseTaskService;
import fu.hl.g64.motorflow.partner.entity.Customer;
import fu.hl.g64.motorflow.partner.repository.CustomerRepository;
import fu.hl.g64.motorflow.receivable.entity.Payment;
import fu.hl.g64.motorflow.receivable.entity.Receivable;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentStatus;
import fu.hl.g64.motorflow.receivable.helper.TransactionReferences;
import fu.hl.g64.motorflow.receivable.repository.PaymentRepository;
import fu.hl.g64.motorflow.receivable.repository.ReceivableRepository;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.SalesOrderLine;
import fu.hl.g64.motorflow.sales.entity.enums.PriceType;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.sales.helper.OrderCollections;
import fu.hl.g64.motorflow.sales.helper.OrderDeposits;
import fu.hl.g64.motorflow.sales.helper.OrderPricing;
import fu.hl.g64.motorflow.sales.helper.PickingGuide;
import fu.hl.g64.motorflow.sales.helper.SalesOrderHistory;
import fu.hl.g64.motorflow.sales.helper.WaitingOrderReadiness;
import fu.hl.g64.motorflow.sales.repository.SalesOrderLineRepository;
import fu.hl.g64.motorflow.sales.repository.SalesOrderRepository;
import fu.hl.g64.motorflow.sales.service.SalesOrderService;
import fu.hl.g64.motorflow.sales.service.impl.SalesOrderSettlementServiceImpl;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.CLOCK;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.product;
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
 * Report 5.1 sheet base for SalesOrderSettlementServiceImpl (clock 2026-11-27 10:00).
 * Store 2; actors Owner 1, BM 21 (store 2), BM 31 (store 3); parts P1, P2; customers C1 (not eligible), C2
 * (credit ELIGIBLE). Orders of total 500,000 (P1 x4 @ 100,000, P2 x2 @ 50,000).
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
abstract class SettlementSheetUnitTestBase {

    static final long P1 = 1, P2 = 2;
    static final long C1 = 1, C2 = 2;

    @Mock SalesOrderRepository orders;
    @Mock SalesOrderLineRepository orderLines;
    @Mock ProductRepository products;
    @Mock CustomerRepository customers;
    @Mock PaymentRepository payments;
    @Mock ReceivableRepository receivables;
    @Mock AuditLogRepository auditLog;
    @Mock WarehouseTaskRepository tasks;
    @Mock WarehouseTaskService warehouseTasks;
    @Mock NotificationService notifications;
    @Mock AttachmentService attachments;
    @Mock InventoryPostingService inventory;
    @Mock OrderPricing pricing;
    @Mock PickingGuide guide;
    @Mock SalesOrderService salesOrders;
    @Mock TransactionTemplate transactions;
    @Mock MessageSource messages;
    @Mock PlatformTransactionManager transactionManager;
    @Mock WaitingOrderReadiness readiness;

    SalesOrderSettlementServiceImpl service;
    OrderCollections collections;
    final AuthenticatedUser owner = auth(1, Role.OWNER, null);
    final AuthenticatedUser manager2 = auth(21, Role.BRANCH_MANAGER, 2L);
    final AuthenticatedUser manager3 = auth(31, Role.BRANCH_MANAGER, 3L);

    final Map<Long, SalesOrder> saved = new LinkedHashMap<>();
    final List<SalesOrderLine> lines = new ArrayList<>();
    final List<Payment> paid = new ArrayList<>();
    final List<Receivable> createdReceivables = new ArrayList<>();
    final List<AuditLog> history = new ArrayList<>();
    final List<WarehouseTask> openPickings = new ArrayList<>();
    final Map<Long, Integer> sellable = new HashMap<>();
    final Map<Long, Product> parts = new HashMap<>();
    final Map<Long, Customer> allCustomers = new HashMap<>();
    BigDecimal threshold = new BigDecimal("20");
    long nextPayment = 700, nextLog = 1, nextReceivable = 800;

    @BeforeEach
    void baseData() {
        collections = new OrderCollections(payments);
        OrderDeposits deposits = new OrderDeposits(orders, auditLog, CLOCK);
        service = new SalesOrderSettlementServiceImpl(orders, orderLines, products, customers, payments,
                new TransactionReferences(payments, transactionManager), receivables, auditLog, tasks,
                warehouseTasks, notifications, attachments, inventory, collections, deposits, pricing, guide,
                salesOrders, transactions, messages, readiness, CLOCK);

        parts.put(P1, product(P1, "P1", ProductStatus.ACTIVE));
        parts.put(P2, product(P2, "P2", ProductStatus.ACTIVE));
        sellable.put(P1, 4);
        sellable.put(P2, 2);

        Customer c1 = withId(Customer.create("C1", "0901000001", "Ha Noi", null, 1L, NOW.minusMonths(3)), C1);
        Customer c2 = withId(Customer.create("C2", "0901000002", "Ha Noi", null, 1L, NOW.minusMonths(3)), C2);
        c2.grantCredit(NOW.minusMonths(2));
        allCustomers.put(C1, c1);
        allCustomers.put(C2, c2);

        when(customers.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(allCustomers.get(inv.<Long>getArgument(0))));
        when(customers.findByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(allCustomers.get(inv.<Long>getArgument(0))));

        when(orders.findByIdForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(saved.get(
                inv.<Long>getArgument(0))));
        when(orders.sumDepositAppliedFrom(anyLong())).thenAnswer(inv -> {
            long id = inv.<Long>getArgument(0);
            return Optional.ofNullable(saved.get(id)).map(SalesOrder::getDepositAppliedAmount).orElse(0L)
                    + saved.values().stream().filter(child -> Objects.equals(child.getSplitFromOrderId(), id)
                            && child.getDepositExpiresOn() == null)
                    .mapToLong(SalesOrder::getDepositAppliedAmount).sum();
        });
        when(orderLines.findBySalesOrderIdOrderByLineNoAsc(anyLong())).thenAnswer(inv -> lines.stream()
                .filter(line -> line.getSalesOrderId() == inv.<Long>getArgument(0))
                .sorted(Comparator.comparing(SalesOrderLine::getLineNo)).toList());
        when(products.findAllById(any())).thenAnswer(inv -> {
            List<Product> found = new ArrayList<>();
            inv.<Iterable<Long>>getArgument(0).forEach(id -> {
                if (parts.containsKey(id)) {
                    found.add(parts.get(id));
                }
            });
            return found;
        });
        when(guide.parts(anyLong(), anyCollection(), any(), any())).thenAnswer(inv -> {
            Map<Long, PickingGuide.Part> found = new HashMap<>();
            inv.<Collection<Long>>getArgument(1).forEach(id -> found.put(id, new PickingGuide.Part(
                    sellable.getOrDefault(id, 0), 0, null, null, List.of(), List.of())));
            return found;
        });
        when(pricing.discountThreshold(any())).thenAnswer(inv -> threshold);
        // HKD item 2a: completing an order fixes the VAT rate in force (1% while Owner has set none).
        when(pricing.householdVatRate(any())).thenReturn(BigDecimal.ONE);
        when(transactions.execute(any())).thenAnswer(inv -> inv.<TransactionCallback<?>>getArgument(0)
                .doInTransaction(null));
        doAnswer(inv -> {
            inv.<Consumer<TransactionStatus>>getArgument(0).accept(null);
            return null;
        }).when(transactions).executeWithoutResult(any());
        when(messages.getMessage(anyString(), any(), anyString(), any())).thenAnswer(inv -> inv.getArgument(0));

        when(payments.findBySalesOrderIdOrderByRecordedAtAscIdAsc(anyLong())).thenAnswer(inv -> paid.stream()
                .filter(row -> Objects.equals(row.getSalesOrderId(), inv.getArgument(0))).toList());
        when(payments.sumCorrections(any())).thenReturn(List.of());
        when(payments.findByTransactionReference(anyString())).thenAnswer(inv -> paid.stream()
                .filter(row -> inv.getArgument(0).equals(row.getTransactionReference())
                        && row.getStatus() != PaymentStatus.REJECTED).toList());
        when(payments.saveAndFlush(any())).thenAnswer(inv -> {
            Payment row = withId(inv.<Payment>getArgument(0), nextPayment++);
            paid.add(row);
            return row;
        });
        when(receivables.save(any())).thenAnswer(inv -> {
            Receivable rec = withId(inv.<Receivable>getArgument(0), nextReceivable++);
            createdReceivables.add(rec);
            return rec;
        });
        when(inventory.takeOutAll(anyList())).thenAnswer(inv -> {
            List<List<LotQuantity>> taken = new ArrayList<>();
            long lot = 900;
            for (OutPosting out : inv.<List<OutPosting>>getArgument(0)) {
                taken.add(List.of(new LotQuantity(lot++, out.quantity())));
            }
            return taken;
        });
        when(auditLog.save(any())).thenAnswer(inv -> {
            AuditLog step = withId(inv.<AuditLog>getArgument(0), nextLog++);
            history.add(step);
            return step;
        });
        when(auditLog.findByEntityTypeAndEntityIdAndActionInOrderByOccurredAtDescIdDesc(anyString(), anyLong(),
                anyList())).thenAnswer(inv -> history.stream()
                .filter(step -> step.getEntityId().equals(inv.getArgument(1))
                        && inv.<List<String>>getArgument(2).contains(step.getAction()))
                .sorted(Comparator.comparing(AuditLog::getOccurredAt).thenComparing(AuditLog::getId).reversed())
                .toList());
        when(tasks.findOpenPickings(anyCollection())).thenAnswer(inv -> List.copyOf(openPickings));
    }

    SalesOrder confirmedOrder(long id, Long customerId) {
        SalesOrder.Customer cust = customerId == null
                ? new SalesOrder.Customer(null, "Khach le", null, null)
                : new SalesOrder.Customer(customerId, allCustomers.get(customerId).getCustomerName(),
                allCustomers.get(customerId).getPhone(), "Ha Noi");
        SalesOrder found = withId(SalesOrder.create(2L, cust, PriceType.WHOLESALE, BigDecimal.ZERO.setScale(2),
                null, 21L, NOW.minusHours(2)), id);
        found.picked(NOW.minusHours(1));
        saved.put(id, found);
        SalesOrderLine l1 = withId(SalesOrderLine.create(id, 1, P1, 4, 100_000L, 100_000L), id * 10 + 1);
        l1.recordPicked(4);
        l1.deliver(4);
        SalesOrderLine l2 = withId(SalesOrderLine.create(id, 2, P2, 2, 50_000L, 50_000L), id * 10 + 2);
        l2.recordPicked(2);
        l2.deliver(2);
        lines.addAll(List.of(l1, l2));
        found.confirm(21L, NOW.minusMinutes(30));
        history.add(withId(AuditLog.record(SalesOrderHistory.ENTITY, id, SalesOrderHistory.CREATED, 21L, null, null,
                SalesOrderHistory.snapshot(1, null, found, List.of(l1, l2)), NOW.minusHours(2)), nextLog++));
        return found;
    }

    SalesOrder waitingOrder(long id, long depositAmount, LocalDate expiresOn) {
        SalesOrder found = withId(SalesOrder.create(2L, new SalesOrder.Customer(C2, "C2", "0901000002", "Ha Noi"),
                PriceType.WHOLESALE, BigDecimal.ZERO.setScale(2), null, 21L, NOW.minusDays(2)), id);
        found.waitForStock();
        if (expiresOn != null) {
            found.setDepositExpiry(expiresOn, NOW.minusDays(1));
        }
        saved.put(id, found);
        if (depositAmount > 0) {
            paid.add(withId(Payment.deposit(id, depositAmount, null, PaymentMethod.CASH, null, true, 21L,
                    NOW.minusDays(1)), nextPayment++));
        }
        return found;
    }

    Payment collected(long id, long orderId, long amount, boolean verified) {
        Payment row = withId(Payment.orderPayment(orderId, amount, null, PaymentMethod.CASH, null, verified, 21L,
                NOW.minusMinutes(20)), id);
        paid.add(row);
        return row;
    }

    void status(SalesOrder target, SalesOrderStatus status) {
        with(target, "status", status);
    }
}
