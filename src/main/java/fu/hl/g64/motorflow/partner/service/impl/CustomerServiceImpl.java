package fu.hl.g64.motorflow.partner.service.impl;

import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.common.dto.PageResponse;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.common.error.EditConflict;
import fu.hl.g64.motorflow.common.text.PhoneKey;
import fu.hl.g64.motorflow.common.text.SearchText;
import fu.hl.g64.motorflow.partner.dto.CustomerDetailResponse;
import fu.hl.g64.motorflow.partner.dto.CustomerRequest;
import fu.hl.g64.motorflow.partner.dto.CustomerResponse;
import fu.hl.g64.motorflow.partner.entity.Customer;
import fu.hl.g64.motorflow.partner.entity.enums.CreditStatus;
import fu.hl.g64.motorflow.partner.entity.enums.EventType;
import fu.hl.g64.motorflow.partner.repository.CustomerRepository;
import fu.hl.g64.motorflow.receivable.entity.Payment;
import fu.hl.g64.motorflow.receivable.entity.PaymentAllocation;
import fu.hl.g64.motorflow.receivable.entity.Receivable;
import fu.hl.g64.motorflow.receivable.repository.PaymentAllocationRepository;
import fu.hl.g64.motorflow.receivable.repository.PaymentRepository;
import fu.hl.g64.motorflow.receivable.repository.ReceivableRepository;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.repository.SalesOrderLineRepository;
import fu.hl.g64.motorflow.sales.repository.SalesOrderRepository;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.Store;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import fu.hl.g64.motorflow.store.helper.StoreScope;
import fu.hl.g64.motorflow.partner.service.CustomerService;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class CustomerServiceImpl implements CustomerService {

    /** Credit grants and revocations by Owner (UC-62, UC-63) are kept in audit_log as CREDIT_ + event type. */
    private static final String CREDIT_PREFIX = "CREDIT_";
    private static final Set<String> CREDIT_ACTIONS = Set.of(CREDIT_PREFIX + EventType.GRANTED, CREDIT_PREFIX + EventType.REVOKED);

    /** Rows of the order and payment lists on the detail screen; older ones are counted but not listed. */
    private static final int HISTORY_SIZE = 20;

    private final CustomerRepository customers;
    private final ReceivableRepository receivables;
    private final PaymentRepository payments;
    private final PaymentAllocationRepository allocations;
    private final SalesOrderRepository salesOrders;
    private final SalesOrderLineRepository salesOrderLines;
    private final StoreRepository stores;
    private final UserAccountRepository users;
    private final StoreScope storeScope;
    private final AuditLogRepository auditLog;
    private final Clock clock;

    @Transactional(readOnly = true)
    @Override
    public PageResponse<CustomerResponse> list(AuthenticatedUser user, String q, CreditStatus creditStatus,
                                               boolean hasDebt, int page, int size) {
        // "Chỉ khách đang nợ": still owing at the viewer's own store, or anywhere for a viewer without a store,
        // the same figure the list shows as "Nợ tại cửa hàng" or "Tổng nợ".
        Set<Long> debtors = hasDebt ? debtorIds(user.storeId()) : null;
        Page<Customer> found = customers.findAll(matching(q, creditStatus, debtors),
                PageRequest.of(PageResponse.pageNo(page), Math.clamp(size, 1, 100), Sort.by("customerName", "id")));
        if (found.isEmpty()) {
            return PageResponse.of(found, List.of());
        }
        List<OpenDebt> debts = unsettledDebts(found.map(Customer::getId).getContent());
        return PageResponse.of(found, found.getContent().stream().map(c -> withDebts(c, debts, user)).toList());
    }

    @Transactional(readOnly = true)
    @Override
    public CustomerDetailResponse detail(AuthenticatedUser user, long id) {
        Customer customer = find(id);
        Long storeId = storeScope.seesEveryStore(user) ? null : user.storeId();
        List<OpenDebt> debts = unsettledDebts(List.of(id));
        List<OpenDebt> visibleDebts = debts.stream()
                .filter(d -> storeId == null || d.receivable().getStoreId().equals(storeId)).toList();
        List<AuditLog> credit = auditLog.findByEntityTypeAndEntityIdAndActionInOrderByOccurredAtDescIdDesc("CUSTOMER", id,
                CREDIT_ACTIONS);

        Pageable newest = PageRequest.of(0, HISTORY_SIZE, Sort.by(Sort.Direction.DESC, "id"));
        Page<SalesOrder> orders = salesOrders.findByCustomer(id, storeId, newest);
        Page<Payment> paid = payments.findByCustomer(id, storeId, newest);
        Map<Long, List<Long>> receivablesByPayment = allocations.findByPaymentIdInAndReversedAtIsNull(
                paid.map(Payment::getId).getContent())
                .stream().collect(Collectors.groupingBy(PaymentAllocation::getPaymentId,
                        Collectors.mapping(PaymentAllocation::getReceivableId, Collectors.toList())));

        Map<Long, String> storeNames = storeNames(Stream.concat(
                visibleDebts.stream().map(d -> d.receivable().getStoreId()), orders.stream().map(SalesOrder::getStoreId)));
        Map<Long, String> deciders = users.findAllById(credit.stream().map(AuditLog::getActorId)
                .collect(Collectors.toSet())).stream().collect(Collectors.toMap(UserAccount::getId, UserAccount::getFullName));
        Map<Long, Long> totals = orderTotals(orders.map(SalesOrder::getId).getContent());

        return new CustomerDetailResponse(withDebts(customer, debts, user),
                credit.stream().map(e -> new CustomerDetailResponse.CreditEvent(
                        EventType.valueOf(e.getAction().substring(CREDIT_PREFIX.length())), e.getReason(),
                        deciders.get(e.getActorId()), e.getOccurredAt())).toList(),
                visibleDebts.stream().map(d -> {
                    Receivable r = d.receivable();
                    return new CustomerDetailResponse.DebtRow(r.getId(), r.getOriginType(), r.getStoreId(),
                            storeNames.get(r.getStoreId()), r.getSalesOrderId(), r.getOriginalAmount(), d.remaining(),
                            r.getRecognizedAt());
                }).toList(),
                orders.map(o -> new CustomerDetailResponse.OrderRow(o.getId(), o.getStoreId(), storeNames.get(o.getStoreId()),
                        o.getStatus(), o.getCompletionType(), totals.getOrDefault(o.getId(), 0L), o.getCreatedAt(),
                        o.getCompletedAt())).getContent(),
                orders.getTotalElements(),
                paid.map(p -> new CustomerDetailResponse.PaymentRow(p.getId(), p.getPaymentType(), p.getSalesOrderId(),
                        receivablesByPayment.getOrDefault(p.getId(), List.of()), p.getAmount(), p.getPaymentMethod(),
                        p.getStatus(), p.getRecordedAt()))
                        .getContent(),
                paid.getTotalElements());
    }

    @Transactional
    @Override
    public CustomerResponse create(AuthenticatedUser actor, CustomerRequest request) {
        requireUnusedPhone(request.phone(), null);
        LocalDateTime now = LocalDateTime.now(clock);
        Customer customer = customers.save(Customer.create(request.customerName().strip(), blankToNull(request.phone()),
                blankToNull(request.address()), blankToNull(request.taxCode()), actor.id(), now));
        auditLog.save(AuditLog.record("CUSTOMER", customer.getId(), "CUSTOMER_CREATED", actor.id(), null, now));
        return withDebts(customer, List.of(), actor);
    }

    @Transactional
    @Override
    public CustomerResponse update(AuthenticatedUser actor, long id, CustomerRequest request) {
        // Saving writes every column, credit_status included, so wait for a credit decision on the same customer.
        Customer customer = customers.findByIdForUpdate(id)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG74"));
        EditConflict.require(request.expectedUpdatedAt(), customer.getUpdatedAt());
        requireUnusedPhone(request.phone(), customer);
        LocalDateTime now = LocalDateTime.now(clock);
        customer.update(request.customerName().strip(), blankToNull(request.phone()), blankToNull(request.address()),
                blankToNull(request.taxCode()), now);
        auditLog.save(AuditLog.record("CUSTOMER", id, "CUSTOMER_UPDATED", actor.id(), null, now));
        return withDebts(customer, unsettledDebts(List.of(id)), actor);
    }

    /**
     * Two customers may not share a phone number, however it is written (MSG387). {@code edited} keeps its own number,
     * even one that was already shared before this rule, so its other details can still be corrected.
     */
    private void requireUnusedPhone(String phone, Customer edited) {
        String key = PhoneKey.of(phone);
        if (edited != null && edited.getPhone() != null && PhoneKey.of(edited.getPhone()).equals(key)) {
            return;
        }
        customers.lockPhone(key);
        customers.findByPhoneKey(key).stream().findFirst().ifPresent(other -> {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG387", phone.strip(), other.getCustomerName());
        });
    }

    /** An unsettled receivable and what is still owed on it. */
    private record OpenDebt(Receivable receivable, long remaining) {
    }

    private List<OpenDebt> unsettledDebts(Collection<Long> customerIds) {
        // A correction can never make the customer owe less than nothing.
        return receivables.findUnsettledWithRemaining(customerIds).stream()
                .map(row -> new OpenDebt((Receivable) row[0], Math.max(0, ((Number) row[1]).longValue())))
                .toList();
    }

    private static CustomerResponse withDebts(Customer customer, List<OpenDebt> debts, AuthenticatedUser viewer) {
        long total = 0;
        long atOwnStore = 0;
        for (OpenDebt debt : debts) {
            if (debt.receivable().getCustomerId().equals(customer.getId())) {
                total += debt.remaining();
                if (debt.receivable().getStoreId().equals(viewer.storeId())) {
                    atOwnStore += debt.remaining();
                }
            }
        }
        return CustomerResponse.from(customer, total, viewer.storeId() == null ? null : atOwnStore);
    }

    private Map<Long, Long> orderTotals(List<Long> orderIds) {
        if (orderIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> totals = new HashMap<>();
        salesOrderLines.currentTotals(orderIds).forEach(row -> totals.put((Long) row[0], ((Number) row[1]).longValue()));
        return totals;
    }

    private Map<Long, String> storeNames(Stream<Long> storeIds) {
        return stores.findAllById(storeIds.collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Store::getId, Store::getStoreName));
    }

    private Set<Long> debtorIds(Long storeId) {
        return receivables.findUnsettledWithRemainingAt(storeId).stream()
                .filter(row -> ((Number) row[1]).longValue() > 0)
                .map(row -> ((Receivable) row[0]).getCustomerId())
                .collect(Collectors.toSet());
    }

    /** {@code onlyIds}, when not null, keeps only those customers. */
    private static Specification<Customer> matching(String q, CreditStatus creditStatus, Set<Long> onlyIds) {
        return (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            if (StringUtils.hasText(q)) {
                String digits = q.strip().replace(" ", "");
                List<Predicate> any = new ArrayList<>(List.of(
                        SearchText.like(cb, root.get("customerName"), SearchText.likePattern(q))));
                String phone = PhoneKey.searched(q);
                if (phone != null) {
                    any.add(cb.like(cb.function("phone_key", String.class, root.get("phone")), "%" + phone + "%"));
                }
                if (digits.matches("[0-9]{1,18}")) {
                    any.add(cb.equal(root.get("id"), Long.parseLong(digits)));
                }
                where.add(cb.or(any.toArray(Predicate[]::new)));
            }
            if (creditStatus != null) {
                where.add(cb.equal(root.get("creditStatus"), creditStatus));
            }
            if (onlyIds != null) {
                where.add(onlyIds.isEmpty() ? cb.disjunction() : root.get("id").in(onlyIds));
            }
            return cb.and(where.toArray(Predicate[]::new));
        };
    }

    private Customer find(long id) {
        return customers.findById(id).orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG74"));
    }

    private static String blankToNull(String value) {
        return StringUtils.hasText(value) ? value.strip() : null;
    }
}
