package fu.hl.g64.motorflow.transfer.service.impl;

import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.entity.enums.AccountStatus;
import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.common.dto.PageResponse;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.common.text.SearchText;
import fu.hl.g64.motorflow.inventory.entity.StockBalance;
import fu.hl.g64.motorflow.inventory.helper.SellableStock;
import fu.hl.g64.motorflow.operation.service.NotificationService;
import fu.hl.g64.motorflow.receiving.entity.PurchaseOrder;
import fu.hl.g64.motorflow.receiving.entity.enums.PurchaseOrderStatus;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.Store;
import fu.hl.g64.motorflow.store.entity.enums.StoreStatus;
import fu.hl.g64.motorflow.store.helper.StoreScope;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import fu.hl.g64.motorflow.transfer.dto.LowStockSuggestionResponse;
import fu.hl.g64.motorflow.transfer.dto.ReplenishmentCreateRequest;
import fu.hl.g64.motorflow.transfer.dto.ReplenishmentDetailResponse;
import fu.hl.g64.motorflow.transfer.dto.ReplenishmentRowResponse;
import fu.hl.g64.motorflow.transfer.dto.ReplenishmentSearch;
import fu.hl.g64.motorflow.transfer.dto.ToPurchaseRequest;
import fu.hl.g64.motorflow.transfer.entity.ReplenishmentRequest;
import fu.hl.g64.motorflow.transfer.entity.ReplenishmentRequestLine;
import fu.hl.g64.motorflow.transfer.entity.TransferOrder;
import fu.hl.g64.motorflow.transfer.entity.enums.ReplenishmentRequestStatus;
import fu.hl.g64.motorflow.transfer.entity.enums.TransferOrderStatus;
import fu.hl.g64.motorflow.transfer.helper.RequestedParts;
import fu.hl.g64.motorflow.transfer.helper.TransferReconciliation;
import fu.hl.g64.motorflow.transfer.repository.ReplenishmentRequestLineRepository;
import fu.hl.g64.motorflow.transfer.repository.ReplenishmentRequestRepository;
import fu.hl.g64.motorflow.transfer.repository.TransferOrderLineRepository;
import fu.hl.g64.motorflow.transfer.repository.TransferOrderRepository;
import fu.hl.g64.motorflow.transfer.service.ReplenishmentRequestService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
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
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ReplenishmentRequestServiceImpl implements ReplenishmentRequestService {

    /** A request code as people type it: "YBS-0012", "ybs 12", "YBS - 012". */
    private static final Pattern CODE = Pattern.compile("(?i)ybs[-\\s]*0*(\\d+)");
    /** A code still being typed ("YBS", "ybs-", "YBS-00"): every request may still match, so it filters nothing. */
    private static final Pattern CODE_PREFIX = Pattern.compile("(?i)ybs[-\\s]*0*");
    private static final Pattern DIGITS = Pattern.compile("\\d+");

    private final ReplenishmentRequestRepository requests;
    private final ReplenishmentRequestLineRepository lines;
    private final TransferOrderRepository transferOrders;
    private final TransferOrderLineRepository transferLines;
    private final ProductRepository products;
    private final StoreRepository stores;
    private final StoreScope storeScope;
    private final UserAccountRepository users;
    private final NotificationService notifications;
    private final RequestedParts requestedParts;
    private final TransferReconciliation reconciliation;
    private final AuditLogRepository auditLog;
    private final SellableStock sellable;
    private final Clock clock;

    // UC-68
    @Transactional
    @Override
    public ReplenishmentDetailResponse create(AuthenticatedUser user, ReplenishmentCreateRequest body) {
        Store store = requestingStore(user, body.storeId());
        requestedParts.requireBuyable(body.lines().stream().map(ReplenishmentCreateRequest.Line::productId).toList());
        LocalDateTime now = LocalDateTime.now(clock);
        ReplenishmentRequest request = requests.save(ReplenishmentRequest.create(store.getId(), note(body), user.id(),
                now));
        saveLines(request, body);
        notifyCoordinators(user, store, request, body.lines().size());
        return detail(request);
    }

    @Transactional(readOnly = true)
    @Override
    public List<LowStockSuggestionResponse> lowStockSuggestions(AuthenticatedUser user, Long storeId) {
        long store = requestingStore(user, storeId).getId();
        List<ReplenishmentRequestLineRepository.LowStockPart> parts = lines.findLowStockParts(store);
        List<Long> productIds = parts.stream().map(row -> row.getProduct().getId()).toList();
        Map<Long, Integer> expired = sellable.expiredInStore(store, productIds, LocalDate.now(clock));
        Map<Long, Integer> held = sellable.heldInStore(store, productIds, null);
        List<LowStockSuggestionResponse> suggestions = new ArrayList<>();
        for (ReplenishmentRequestLineRepository.LowStockPart row : parts) {
            StockBalance balance = row.getBalance();
            long productId = row.getProduct().getId();
            int available = balance.getAvailableQty();
            int expiredQty = expired.getOrDefault(productId, 0);
            int reserved = held.getOrDefault(productId, 0);
            if (SellableStock.below(balance.getLowStockThreshold(), available, expiredQty, reserved)) {
                suggestions.add(LowStockSuggestionResponse.from(balance, row.getProduct(),
                        SellableStock.sellable(available, expiredQty, reserved)));
            }
        }
        return suggestions;
    }

    // UC-69
    @Transactional(readOnly = true)
    @Override
    public PageResponse<ReplenishmentRowResponse> list(AuthenticatedUser user, ReplenishmentSearch search, int page,
                                                       int size) {
        Long storeId = storeScope.seesEveryStore(user) ? search.storeId()
                : storeScope.viewableStore(user, search.storeId()).getId();
        TextQuery q = TextQuery.of(search.q());
        Page<ReplenishmentRequestRepository.RequestRow> found = requests.search(search.status(), storeId, search.from(),
                search.to(), q.present(), q.id(), q.pattern(),
                PageRequest.of(PageResponse.pageNo(page), Math.clamp(size, 1, 100)));
        return PageResponse.of(found, found.stream().map(ReplenishmentRequestServiceImpl::row).toList());
    }

    /**
     * The search text as the query takes it: a request id when it reads as a code, and a LIKE pattern for store
     * names without case or accents (R-01).
     */
    private record TextQuery(boolean present, Long id, String pattern) {

        static TextQuery of(String raw) {
            if (raw == null || raw.isBlank()) {
                return new TextQuery(false, null, "");
            }
            String text = raw.trim();
            if (CODE_PREFIX.matcher(text).matches()) {
                return new TextQuery(false, null, "");
            }
            Matcher code = CODE.matcher(text);
            String digits = code.matches() ? code.group(1) : DIGITS.matcher(text).matches() ? text : null;
            Long id = null;
            if (digits != null) {
                try {
                    id = Long.parseLong(digits);
                } catch (NumberFormatException tooLong) {
                    // Digits beyond a Long cannot be an id, so only the store name can match.
                }
            }
            return new TextQuery(true, id, SearchText.likePattern(text));
        }
    }

    // UC-70
    @Transactional(readOnly = true)
    @Override
    public ReplenishmentDetailResponse detail(AuthenticatedUser user, long id) {
        ReplenishmentRequest request = requests.findSubmitted(id)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG95"));
        if (!storeScope.seesEveryStore(user) && !request.getRequestingStoreId().equals(user.storeId())) {
            throw new BusinessException(HttpStatus.FORBIDDEN, "MSG05");
        }
        return detail(request);
    }

    // BR-55
    @Transactional
    @Override
    public ReplenishmentDetailResponse toPurchase(AuthenticatedUser user, long id, ToPurchaseRequest body) {
        if (!storeScope.seesEveryStore(user)) {
            throw new BusinessException(HttpStatus.FORBIDDEN, "MSG05");
        }
        ReplenishmentRequest request = requests.findByIdForUpdate(id)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG95"));
        if (request.getStatus() == ReplenishmentRequestStatus.CLOSED) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG29");
        }
        List<Long> ids = body.lines().stream().map(ToPurchaseRequest.Line::productId).toList();
        if (ids.stream().distinct().count() != ids.size()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG93");
        }
        List<ReplenishmentRequestLine> requested = lines.findByReplenishmentRequestIdOrderById(id);
        Map<Long, ReplenishmentRequestLine> byProduct = requested.stream()
                .collect(Collectors.toMap(ReplenishmentRequestLine::getProductId, Function.identity()));
        Map<Long, Long> planned = byProduct(transferLines.plannedByProduct(id));
        Map<Long, Long> ordered = byProduct(requests.orderedByProduct(id));
        Map<Long, Product> parts = products.findAllById(ids).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
        List<Map<String, Object>> changes = new ArrayList<>();
        for (int i = 0; i < body.lines().size(); i++) {
            ToPurchaseRequest.Line line = body.lines().get(i);
            ReplenishmentRequestLine target = byProduct.get(line.productId());
            if (target == null) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG204", i + 1);
            }
            long minOrdered = ordered.getOrDefault(line.productId(), 0L);
            if (line.toPurchaseQty() < minOrdered) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG367", parts.get(line.productId()).getSku(),
                        minOrdered);
            }
            long limit = target.getRequestedQty() - planned.getOrDefault(line.productId(), 0L);
            if (line.toPurchaseQty() > limit) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG205", parts.get(line.productId()).getSku(),
                        Math.max(limit, 0));
            }
            changes.add(passToPurchase(target, line.toPurchaseQty()));
        }
        recordToPurchase(user, request, changes);
        long partCount = requested.stream().filter(line -> line.getToPurchaseQty() > 0).count();
        if (partCount > 0) {
            String message = "Yêu cầu bổ sung #%d có %d phụ tùng cần mua từ nhà cung cấp".formatted(id, partCount);
            users.findByRoleAndStatus(Role.OWNER, AccountStatus.ACTIVE).stream()
                    .filter(owner -> owner.getId() != user.id())
                    .forEach(owner -> notifications.notify(owner.getId(), "REPLENISHMENT_TO_PURCHASE", message,
                            "REPLENISHMENT_REQUEST", id));
        }
        return detail(request);
    }

    // UC-40 with BR-55
    @Transactional
    @Override
    public void prepareForPurchase(AuthenticatedUser owner, long id, long storeId, Map<Long, Integer> quantities,
                                   boolean includeUnallocated) {
        ReplenishmentRequest request = requests.findByIdForUpdate(id)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG95"));
        if (!request.getRequestingStoreId().equals(storeId)) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG260");
        }
        if (request.getStatus() == ReplenishmentRequestStatus.CLOSED) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG29");
        }
        List<ReplenishmentRequestLine> requested = lines.findByReplenishmentRequestIdOrderById(id);
        Map<Long, Long> planned = byProduct(transferLines.plannedByProduct(id));
        Map<Long, Long> ordered = byProduct(requests.orderedByProduct(id));
        boolean hasRemaining = requested.stream().anyMatch(line -> {
            long alreadyOrdered = ordered.getOrDefault(line.getProductId(), 0L);
            long remainingToPurchase = Math.max(line.getToPurchaseQty() - alreadyOrdered, 0L);
            long unplanned = Math.max(line.getRequestedQty() - planned.getOrDefault(line.getProductId(), 0L)
                    - line.getToPurchaseQty(), 0L);
            return remainingToPurchase + unplanned > 0;
        });
        if (!hasRemaining) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG261", id);
        }
        Set<Long> parts = requested.stream().map(ReplenishmentRequestLine::getProductId).collect(Collectors.toSet());
        int lineNo = 0;
        for (Long productId : quantities.keySet()) {
            lineNo++;
            if (!parts.contains(productId)) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG204", lineNo);
            }
        }
        List<Map<String, Object>> changes = new ArrayList<>();
        for (ReplenishmentRequestLine line : requested) {
            Integer orderedNow = quantities.get(line.getProductId());
            if (orderedNow == null) {
                continue;
            }
            long alreadyOrdered = ordered.getOrDefault(line.getProductId(), 0L);
            long remainingToPurchase = Math.max(line.getToPurchaseQty() - alreadyOrdered, 0L);
            long maxGap = Math.max(line.getRequestedQty() - planned.getOrDefault(line.getProductId(), 0L), 0L);
            if (includeUnallocated) {
                long unallocated = Math.max(maxGap - line.getToPurchaseQty(), 0L);
                if (unallocated > 0) {
                    changes.add(passToPurchase(line, Math.toIntExact(line.getToPurchaseQty() + unallocated)));
                    remainingToPurchase += unallocated;
                }
            }
            // Plan 28/11 #1: check only lines included in this PO; the total purchased >= needed rule is checked at
            // the replenishment-request level when closing.
            if (remainingToPurchase > 0 && orderedNow < remainingToPurchase) {
                throw new BusinessException(HttpStatus.CONFLICT, "MSG262", id,
                        products.findById(line.getProductId()).map(Product::getSku).orElseThrow(),
                        remainingToPurchase);
            }
            int nextToPurchase = Math.max(line.getToPurchaseQty(),
                    Math.toIntExact(Math.min(alreadyOrdered + orderedNow, maxGap)));
            if (nextToPurchase > line.getToPurchaseQty()) {
                changes.add(passToPurchase(line, nextToPurchase));
            }
        }
        if (!changes.isEmpty()) {
            recordToPurchase(owner, request, changes);
        }
    }

    // UC-77 step 6
    @Transactional
    @Override
    public void closeIfDone(AuthenticatedUser user, long requestId, String trigger) {
        ReplenishmentRequest request = requests.findByIdForUpdate(requestId).orElseThrow();
        // A PO not cancelled must be fully received; a cancelled one closes nothing (BR-21, BR-22).
        if (request.getStatus() == ReplenishmentRequestStatus.CLOSED
                || transferOrders.findLinkedOrders(requestId).stream()
                .anyMatch(row -> row.getTransferOrder().getStatus() != TransferOrderStatus.CLOSED)
                || requests.findPurchaseOrders(requestId).stream()
                .anyMatch(row -> row.getPurchaseOrder().getStatus() != PurchaseOrderStatus.CANCELLED
                        && row.getPurchaseOrder().getStatus() != PurchaseOrderStatus.FULLY_RECEIVED)) {
            return;
        }
        Map<Long, Long> fulfilled = reconciliation.fulfilled(requestId);
        // Plan 28/11 #1: total ordered across non-cancelled POs of this request must cover toPurchaseQty.
        Map<Long, Long> ordered = byProduct(requests.orderedByProduct(requestId));
        boolean done = lines.findByReplenishmentRequestIdOrderById(requestId).stream().allMatch(line ->
                ordered.getOrDefault(line.getProductId(), 0L) >= line.getToPurchaseQty()
                        && fulfilled.getOrDefault(line.getProductId(), 0L) + line.getToPurchaseQty()
                        >= line.getRequestedQty());
        if (!done) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        request.close(now);
        auditLog.save(AuditLog.record("REPLENISHMENT_REQUEST", requestId, "REPLENISHMENT_REQUEST_CLOSED", user.id(),
                null, null, Map.of("trigger", trigger), now));
        if (request.getCreatedBy() != user.id()) {
            notifications.notify(request.getCreatedBy(), "REPLENISHMENT_CLOSED",
                    "Yêu cầu bổ sung #%d đã hoàn tất".formatted(requestId), "REPLENISHMENT_REQUEST", requestId);
        }
    }

    /** BR-55: one part's quantity to purchase, and the change for the audit log. */
    private static Map<String, Object> passToPurchase(ReplenishmentRequestLine line, int quantity) {
        Map<String, Object> change = Map.of("product_id", line.getProductId(), "from", line.getToPurchaseQty(), "to",
                quantity);
        line.passToPurchase(quantity);
        return change;
    }

    private void recordToPurchase(AuthenticatedUser user, ReplenishmentRequest request,
                                  List<Map<String, Object>> changes) {
        request.startCoordination();
        auditLog.save(AuditLog.record("REPLENISHMENT_REQUEST", request.getId(), "REPLENISHMENT_TO_PURCHASE_SET",
                user.id(), null, null, Map.of("lines", changes), LocalDateTime.now(clock)));
    }

    // PM 17/11: drafts
    @Transactional(readOnly = true)
    @Override
    public PageResponse<ReplenishmentRowResponse> drafts(AuthenticatedUser user, Long storeId, String q, int page,
                                                         int size) {
        TextQuery text = TextQuery.of(q);
        Page<ReplenishmentRequestRepository.RequestRow> found = requests.findDrafts(user.id(),
                user.role() == Role.OWNER ? storeId : null, text.present(), text.id(), text.pattern(),
                PageRequest.of(PageResponse.pageNo(page), Math.clamp(size, 1, 100)));
        return PageResponse.of(found, found.stream().map(ReplenishmentRequestServiceImpl::row).toList());
    }

    @Transactional
    @Override
    public ReplenishmentDetailResponse createDraft(AuthenticatedUser user, ReplenishmentCreateRequest body) {
        Store store = requestingStore(user, body.storeId());
        requestedParts.requireBuyable(body.lines().stream().map(ReplenishmentCreateRequest.Line::productId).toList());
        ReplenishmentRequest request = requests.save(ReplenishmentRequest.createDraft(store.getId(), note(body),
                user.id(), LocalDateTime.now(clock)));
        saveLines(request, body);
        return detail(request);
    }

    @Transactional(readOnly = true)
    @Override
    public ReplenishmentDetailResponse draft(AuthenticatedUser user, long id) {
        return detail(requests.findById(id).filter(found -> isOwnDraft(user, found)).orElseThrow(this::notFound));
    }

    @Transactional
    @Override
    public ReplenishmentDetailResponse updateDraft(AuthenticatedUser user, long id, ReplenishmentCreateRequest body) {
        ReplenishmentRequest request = lockOwnDraft(user, id);
        rewriteDraft(user, request, body, LocalDateTime.now(clock));
        return detail(request);
    }

    @Transactional
    @Override
    public ReplenishmentDetailResponse submitDraft(AuthenticatedUser user, long id, ReplenishmentCreateRequest body) {
        ReplenishmentRequest request = lockOwnDraft(user, id);
        LocalDateTime now = LocalDateTime.now(clock);
        // UC-68 as for a new request. A refusal rolls the whole transaction back, so the draft keeps what it had.
        Store store = rewriteDraft(user, request, body, now);
        request.submit(now);
        notifyCoordinators(user, store, request, body.lines().size());
        return detail(request);
    }

    @Transactional
    @Override
    public void deleteDraft(AuthenticatedUser user, long id) {
        ReplenishmentRequest request = lockOwnDraft(user, id);
        lines.deleteByReplenishmentRequestId(id);
        requests.delete(request);
    }

    /** Only its creator knows a draft exists: any other caller, and any id of a real request, gets MSG95. */
    private static boolean isOwnDraft(AuthenticatedUser user, ReplenishmentRequest request) {
        return request.isDraft() && request.getCreatedBy() == user.id();
    }

    private ReplenishmentRequest lockOwnDraft(AuthenticatedUser user, long id) {
        return requests.findDraftForUpdate(id).filter(found -> isOwnDraft(user, found)).orElseThrow(this::notFound);
    }

    /** Replaces the draft's whole content, checked as UC-68. */
    private Store rewriteDraft(AuthenticatedUser user, ReplenishmentRequest request, ReplenishmentCreateRequest body,
                               LocalDateTime now) {
        Store store = requestingStore(user, body.storeId());
        requestedParts.requireBuyable(body.lines().stream().map(ReplenishmentCreateRequest.Line::productId).toList());
        request.changeDraft(store.getId(), note(body), now);
        lines.deleteByReplenishmentRequestId(request.getId());
        saveLines(request, body);
        return store;
    }

    private void saveLines(ReplenishmentRequest request, ReplenishmentCreateRequest body) {
        lines.saveAll(body.lines().stream().map(line ->
                ReplenishmentRequestLine.create(request.getId(), line.productId(), line.requestedQty())).toList());
    }

    private static String note(ReplenishmentCreateRequest body) {
        return StringUtils.hasText(body.note()) ? body.note().strip() : null;
    }

    private BusinessException notFound() {
        return new BusinessException(HttpStatus.NOT_FOUND, "MSG95");
    }

    private static ReplenishmentRowResponse row(ReplenishmentRequestRepository.RequestRow row) {
        ReplenishmentRequest request = row.getRequest();
        return new ReplenishmentRowResponse(request.getId(), request.getRequestingStoreId(), row.getStoreName(),
                request.getStatus(), row.getLineCount(), row.getTotalRequestedQty(), request.getCreatedBy(),
                row.getCreatedByName(), request.getCreatedAt(), request.getClosedAt());
    }

    /** UC-68: a Branch Manager's own store, or the store the Owner chose; only the Owner may stock a planned store. */
    private Store requestingStore(AuthenticatedUser user, Long requested) {
        boolean owner = user.role() == Role.OWNER;
        if (owner && requested == null) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG02");
        }
        if (!owner && requested != null && !requested.equals(user.storeId())) {
            throw new BusinessException(HttpStatus.FORBIDDEN, "MSG05");
        }
        return stores.findById(owner ? requested : user.storeId())
                .filter(s -> s.getStatus() == StoreStatus.ACTIVE || (owner && s.getStatus() == StoreStatus.PLANNED))
                .orElseThrow(() -> new BusinessException(HttpStatus.BAD_REQUEST, "MSG46"));
    }

    /** BR-56: the central warehouse Branch Manager and the Owner coordinate; the creator already knows. */
    private void notifyCoordinators(AuthenticatedUser user, Store store, ReplenishmentRequest request, int partCount) {
        List<UserAccount> recipients = new ArrayList<>(users.findByRoleAndStatus(Role.OWNER, AccountStatus.ACTIVE));
        stores.findByIsCentralTrue().ifPresent(central -> recipients.addAll(users.findByRoleAndStoreIdAndStatus(
                Role.BRANCH_MANAGER, central.getId(), AccountStatus.ACTIVE)));
        String message = "Cửa hàng %s yêu cầu bổ sung %d phụ tùng (yêu cầu #%d)."
                .formatted(store.getStoreName(), partCount, request.getId());
        recipients.stream().filter(recipient -> recipient.getId() != user.id()).forEach(recipient ->
                notifications.notify(recipient.getId(), "REPLENISHMENT_REQUESTED", message, "REPLENISHMENT_REQUEST",
                        request.getId()));
    }

    private ReplenishmentDetailResponse detail(ReplenishmentRequest request) {
        long id = request.getId();
        Store store = stores.findById(request.getRequestingStoreId()).orElseThrow();
        String createdByName = users.findById(request.getCreatedBy()).orElseThrow().getFullName();
        List<ReplenishmentRequestLine> requestLines = lines.findByReplenishmentRequestIdOrderById(id);
        Map<Long, Product> parts = products.findAllById(requestLines.stream()
                        .map(ReplenishmentRequestLine::getProductId).toList()).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
        List<TransferOrderLineRepository.PlannedAndDispatched> sent = transferLines.plannedByProduct(id);
        Map<Long, Long> planned = byProduct(sent);
        Map<Long, Long> dispatched = sent.stream().collect(Collectors.toMap(
                TransferOrderLineRepository.PlannedAndDispatched::getProductId,
                TransferOrderLineRepository.PlannedAndDispatched::getDispatchedQty));
        Map<Long, Long> ordered = byProduct(requests.orderedByProduct(id));
        Map<Long, Long> fulfilled = reconciliation.fulfilled(id);
        return new ReplenishmentDetailResponse(id, store.getId(), store.getStoreName(), request.getStatus(),
                request.getNote(), request.getCreatedBy(), createdByName, request.getCreatedAt(), request.getClosedAt(),
                requestLines.stream().map(line -> {
                    Product part = parts.get(line.getProductId());
                    long received = fulfilled.getOrDefault(part.getId(), 0L);
                    return new ReplenishmentDetailResponse.Line(part.getId(), part.getSku(), part.getPartName(),
                            part.getBaseUnit(), line.getRequestedQty(), planned.getOrDefault(part.getId(), 0L),
                            dispatched.getOrDefault(part.getId(), 0L), received,
                            line.getToPurchaseQty(), ordered.getOrDefault(part.getId(), 0L),
                            Math.max(line.getRequestedQty() - received - line.getToPurchaseQty(), 0));
                }).toList(),
                transferOrders.findLinkedOrders(id).stream().map(row -> {
                    TransferOrder order = row.getTransferOrder();
                    return new ReplenishmentDetailResponse.TransferOrderRef(order.getId(), order.getSourceStoreId(),
                            row.getSourceStoreName(), order.getDestStoreId(), order.getStatus(), order.getCreatedAt());
                }).toList(),
                requests.findPurchaseOrders(id).stream().map(row -> {
                    PurchaseOrder order = row.getPurchaseOrder();
                    return new ReplenishmentDetailResponse.PurchaseOrderRef(order.getId(), order.getSupplierId(),
                            row.getSupplierName(), order.getStatus(), order.getCreatedAt());
                }).toList());
    }

    private static Map<Long, Long> byProduct(List<? extends TransferOrderLineRepository.ProductQty> quantities) {
        return quantities.stream().collect(Collectors.toMap(TransferOrderLineRepository.ProductQty::getProductId,
                TransferOrderLineRepository.ProductQty::getQty));
    }
}
