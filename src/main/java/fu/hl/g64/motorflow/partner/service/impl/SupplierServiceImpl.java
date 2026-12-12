package fu.hl.g64.motorflow.partner.service.impl;

import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.common.dto.PageResponse;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.common.error.EditConflict;
import fu.hl.g64.motorflow.common.error.DataIntegrityExceptions;
import fu.hl.g64.motorflow.common.text.PhoneKey;
import fu.hl.g64.motorflow.common.text.SearchText;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyCase;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DiscrepancyCaseStatus;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyCaseRepository;
import fu.hl.g64.motorflow.partner.dto.SupplierDetailResponse;
import fu.hl.g64.motorflow.partner.dto.SupplierOption;
import fu.hl.g64.motorflow.partner.dto.SupplierRequest;
import fu.hl.g64.motorflow.partner.dto.SupplierResponse;
import fu.hl.g64.motorflow.partner.entity.Supplier;
import fu.hl.g64.motorflow.partner.entity.enums.SupplierStatus;
import fu.hl.g64.motorflow.partner.repository.SupplierRepository;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNote;
import fu.hl.g64.motorflow.receiving.entity.PurchaseOrder;
import fu.hl.g64.motorflow.receiving.entity.PurchaseOrderLine;
import fu.hl.g64.motorflow.receiving.entity.enums.PurchaseOrderStatus;
import fu.hl.g64.motorflow.receiving.helper.ReceivingLedger;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteLineRepository;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteRepository;
import fu.hl.g64.motorflow.receiving.repository.PurchaseOrderLineRepository;
import fu.hl.g64.motorflow.receiving.repository.PurchaseOrderRepository;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.Store;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import fu.hl.g64.motorflow.partner.service.SupplierService;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class SupplierServiceImpl implements SupplierService {

    /** Rows of each history list on the detail screen; older ones are counted but not listed. */
    private static final int HISTORY_SIZE = 20;

    private final SupplierRepository suppliers;
    private final PurchaseOrderRepository purchaseOrders;
    private final PurchaseOrderLineRepository purchaseOrderLines;
    private final GoodsReceiptNoteRepository deliveries;
    private final GoodsReceiptNoteLineRepository deliveryLines;
    private final ReceivingLedger receiving;
    private final DiscrepancyCaseRepository discrepancies;
    private final StoreRepository stores;
    private final ProductRepository products;
    private final AuditLogRepository auditLog;
    private final Clock clock;

    @Transactional(readOnly = true)
    @Override
    public PageResponse<SupplierResponse> list(String q, SupplierStatus status, int page, int size) {
        Page<Supplier> found = suppliers.findAll(matching(q, status),
                PageRequest.of(PageResponse.pageNo(page), Math.clamp(size, 1, 100), Sort.by("supplierName", "id")));
        return PageResponse.of(found, found.map(SupplierResponse::from).getContent());
    }

    @Transactional(readOnly = true)
    @Override
    public List<SupplierOption> options(String q, int size) {
        return suppliers.findBy(matching(q, null), query -> query.sortBy(Sort.by("supplierName", "id"))
                        .limit(Math.clamp(size, 1, 50)).all())
                .stream().map(SupplierOption::from).toList();
    }

    @Transactional(readOnly = true)
    @Override
    public SupplierDetailResponse detail(long id) {
        Supplier supplier = find(id);
        Pageable newest = PageRequest.of(0, HISTORY_SIZE, Sort.by(Sort.Direction.DESC, "id"));
        Page<PurchaseOrder> orders = purchaseOrders.findBySupplierIdAndStatusNot(id,
                PurchaseOrderStatus.DRAFT, newest);
        Map<Long, Long> outstanding = purchaseOrders.findBySupplierIdAndStatusIn(id,
                        List.of(PurchaseOrderStatus.AWAITING_DELIVERY, PurchaseOrderStatus.RECEIVING)).stream()
                .collect(Collectors.toMap(PurchaseOrder::getId, order -> outstandingValue(order.getId())));
        Page<GoodsReceiptNote> received = deliveries.findBySupplier(id, newest);
        Page<DiscrepancyCase> cases = discrepancies.findBySupplier(id, newest);

        return new SupplierDetailResponse(SupplierResponse.from(supplier),
                purchaseOrderRows(orders.getContent(), outstanding), orders.getTotalElements(),
                received.map(r -> new SupplierDetailResponse.Delivery(r.getId(), r.getPurchaseOrderId(),
                        r.getDeliveryDocumentNo(), r.getStatus(), r.getArrivedAt(), r.getConfirmedAt())).getContent(),
                received.getTotalElements(),
                discrepancyRows(cases.getContent()), cases.getTotalElements(),
                discrepancies.countBySupplierAndStatus(id, DiscrepancyCaseStatus.OPEN),
                outstanding.size(), outstanding.values().stream().mapToLong(Long::longValue).sum(),
                deliveryLines.sumReceivedValue(id, LocalDate.now(clock).withDayOfYear(1).atStartOfDay()));
    }

    @Transactional
    @Override
    public SupplierResponse create(AuthenticatedUser actor, SupplierRequest request) {
        String name = normalizeName(request.supplierName());
        if (suppliers.existsBySupplierNameIgnoreCase(name)) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG78", name);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Supplier supplier = Supplier.create(name, request.contactName().strip(),
                request.phone().strip(), blankToNull(request.email()), blankToNull(request.address()),
                blankToNull(request.taxCode()), now);
        try {
            supplier = suppliers.saveAndFlush(supplier);
        } catch (DataIntegrityViolationException e) {
            throw conflict(e, name);
        }
        auditLog.save(AuditLog.record("SUPPLIER", supplier.getId(), "SUPPLIER_CREATED", actor.id(), null, now));
        return SupplierResponse.from(supplier);
    }

    @Transactional
    @Override
    public SupplierResponse update(AuthenticatedUser actor, long id, SupplierRequest request) {
        Supplier supplier = lock(id);
        EditConflict.require(request.expectedUpdatedAt(), supplier.getUpdatedAt());
        String name = normalizeName(request.supplierName());
        if (suppliers.existsBySupplierNameIgnoreCaseAndIdNot(name, id)) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG78", name);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        supplier.update(name, request.contactName().strip(), request.phone().strip(),
                blankToNull(request.email()), blankToNull(request.address()), blankToNull(request.taxCode()), now);
        try {
            suppliers.saveAndFlush(supplier);
        } catch (DataIntegrityViolationException e) {
            throw conflict(e, name);
        }
        auditLog.save(AuditLog.record("SUPPLIER", id, "SUPPLIER_UPDATED", actor.id(), null, now));
        return SupplierResponse.from(supplier);
    }

    @Transactional
    @Override
    public void changeStatus(AuthenticatedUser actor, long id, SupplierStatus status) {
        Supplier supplier = lock(id);
        if (supplier.getStatus() == status) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        supplier.changeStatus(status, now);
        String action = status == SupplierStatus.ACTIVE ? "SUPPLIER_ACTIVATED" : "SUPPLIER_DEACTIVATED";
        auditLog.save(AuditLog.record("SUPPLIER", id, action, actor.id(), null, now));
    }

    // shortcut: a few queries per open PO, a supplier has only a handful; read them together if that changes.
    private long outstandingValue(long orderId) {
        ReceivingLedger.Ledger ledger = receiving.of(orderId);
        return purchaseOrderLines.findByPurchaseOrderIdOrderByIdAsc(orderId).stream()
                .mapToLong((PurchaseOrderLine line) -> ledger.outstanding(line.getProductId()) * line.getPurchasePrice())
                .sum();
    }

    private List<SupplierDetailResponse.PurchaseOrder> purchaseOrderRows(List<PurchaseOrder> orders,
                                                                         Map<Long, Long> outstanding) {
        if (orders.isEmpty()) {
            return List.of();
        }
        Map<Long, Object[]> totals = purchaseOrderLines.summarizeByRequest(orders.stream().map(PurchaseOrder::getId).toList())
                .stream().collect(Collectors.toMap(row -> (Long) row[0], Function.identity()));
        Map<Long, String> storeNames = stores.findAllById(orders.stream().map(PurchaseOrder::getStoreId)
                .collect(Collectors.toSet())).stream().collect(Collectors.toMap(Store::getId, Store::getStoreName));

        return orders.stream().map(order -> {
            Object[] total = totals.get(order.getId());
            return new SupplierDetailResponse.PurchaseOrder(order.getId(), order.getStoreId(),
                    storeNames.get(order.getStoreId()), order.getStatus(), order.getExpectedArrival(),
                    total == null ? 0 : (Long) total[1], total == null ? 0 : ((Number) total[2]).longValue(),
                    outstanding.getOrDefault(order.getId(), 0L), order.getCreatedAt());
        }).toList();
    }

    private List<SupplierDetailResponse.Discrepancy> discrepancyRows(List<DiscrepancyCase> cases) {
        Map<Long, Product> productById = products.findAllById(cases.stream().map(DiscrepancyCase::getProductId)
                .collect(Collectors.toSet())).stream().collect(Collectors.toMap(Product::getId, Function.identity()));
        return cases.stream().map(c -> {
            Product product = productById.get(c.getProductId());
            return new SupplierDetailResponse.Discrepancy(c.getId(), c.getGoodsReceiptNoteId(), c.getProductId(),
                    product.getSku(), product.getPartName(), c.getShortQty(), c.getWrongItemQty(), c.getDamagedQty(),
                    c.getRejectedExcessQty(), c.getStatus(), c.getOpenedAt(), c.getClosedAt());
        }).toList();
    }

    private static Specification<Supplier> matching(String q, SupplierStatus status) {
        return (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            if (StringUtils.hasText(q)) {
                Predicate byName = SearchText.like(cb, root.get("supplierName"), SearchText.likePattern(q));
                String phone = PhoneKey.searched(q);
                where.add(phone == null ? byName : cb.or(byName,
                        cb.like(cb.function("phone_key", String.class, root.get("phone")), "%" + phone + "%")));
            }
            if (status != null) {
                where.add(cb.equal(root.get("status"), status));
            }
            return cb.and(where.toArray(Predicate[]::new));
        };
    }

    private Supplier find(long id) {
        return suppliers.findById(id).orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG73"));
    }

    private Supplier lock(long id) {
        return suppliers.findByIdForUpdate(id)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG73"));
    }

    /** Trimmed, with repeated spaces made single, so "Minh  Phát" and "Minh Phát" are the same name. */
    private static String normalizeName(String name) {
        return name.strip().replaceAll("\\s+", " ");
    }

    /**
     * Another Owner saved the same name a moment earlier (ux_supplier_name_ci), or the code sequence met a code
     * typed in by hand before codes were generated.
     */
    private static BusinessException conflict(DataIntegrityViolationException e, String name) {
        return DataIntegrityExceptions.mentionsConstraint(e, "ux_supplier_name_ci")
                ? new BusinessException(HttpStatus.CONFLICT, "MSG78", name)
                : new BusinessException(HttpStatus.CONFLICT, "MSG72");
    }

    private static String blankToNull(String value) {
        return StringUtils.hasText(value) ? value.strip() : null;
    }
}
