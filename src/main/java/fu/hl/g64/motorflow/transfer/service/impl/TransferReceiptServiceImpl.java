package fu.hl.g64.motorflow.transfer.service.impl;

import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.entity.enums.AccountStatus;
import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyCase;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyResolutionEvent;
import fu.hl.g64.motorflow.discrepancy.entity.enums.ClosureType;
import fu.hl.g64.motorflow.discrepancy.entity.enums.ResolutionType;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyCaseRepository;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyResolutionEventRepository;
import fu.hl.g64.motorflow.inventory.dto.LotQuantity;
import fu.hl.g64.motorflow.inventory.dto.OutPosting;
import fu.hl.g64.motorflow.inventory.dto.SplitMovePosting;
import fu.hl.g64.motorflow.inventory.entity.StockMovement.SourceRef;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.inventory.service.InventoryPostingService;
import fu.hl.g64.motorflow.operation.dto.AttachmentUpload;
import fu.hl.g64.motorflow.operation.entity.enums.OwnerType;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.operation.entity.enums.WarehouseTaskStatus;
import fu.hl.g64.motorflow.operation.repository.WarehouseTaskRepository;
import fu.hl.g64.motorflow.operation.service.AttachmentService;
import fu.hl.g64.motorflow.operation.service.NotificationService;
import fu.hl.g64.motorflow.operation.service.WarehouseTaskService;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNote;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNoteLine;
import fu.hl.g64.motorflow.receiving.helper.InspectionNoteRules;
import fu.hl.g64.motorflow.receiving.entity.enums.GoodsReceiptNoteStatus;
import fu.hl.g64.motorflow.receiving.entity.enums.ReceiptType;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteLineRepository;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteRepository;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.helper.StoreScope;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import fu.hl.g64.motorflow.transfer.dto.RecountRequest;
import fu.hl.g64.motorflow.transfer.dto.TransferReceiptRequest;
import fu.hl.g64.motorflow.transfer.dto.TransferReceiptResponse;
import fu.hl.g64.motorflow.transfer.dto.TransferReceiptResultRequest;
import fu.hl.g64.motorflow.transfer.dto.TransferReturnRequest;
import fu.hl.g64.motorflow.transfer.entity.TransferOrder;
import fu.hl.g64.motorflow.transfer.entity.TransferOrderLine;
import fu.hl.g64.motorflow.transfer.entity.enums.TransferOrderStatus;
import fu.hl.g64.motorflow.transfer.helper.TransferReconciliation;
import fu.hl.g64.motorflow.transfer.repository.TransferOrderLineRepository;
import fu.hl.g64.motorflow.transfer.repository.TransferOrderRepository;
import fu.hl.g64.motorflow.transfer.service.TransferReceiptService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class TransferReceiptServiceImpl implements TransferReceiptService {

    private static final String ENTITY = "TRANSFER_ORDER";
    private static final String RECEIPT_ENTITY = "GOODS_RECEIPT_NOTE";
    private static final String RECEIPT_CREATED = "GOODS_RECEIPT_CREATED";

    private final TransferOrderRepository orders;
    private final TransferOrderLineRepository orderLines;
    private final GoodsReceiptNoteRepository receipts;
    private final GoodsReceiptNoteLineRepository receiptLines;
    private final DiscrepancyCaseRepository cases;
    private final DiscrepancyResolutionEventRepository events;
    private final ProductRepository products;
    private final StoreRepository stores;
    private final StoreScope storeScope;
    private final UserAccountRepository users;
    private final TransferReconciliation reconciliation;
    private final InventoryPostingService posting;
    private final WarehouseTaskRepository tasks;
    private final WarehouseTaskService warehouseTasks;
    private final AuditLogRepository auditLog;
    private final NotificationService notifications;
    private final AttachmentService attachments;
    private final Clock clock;

    // UC-106
    @Transactional
    @Override
    public TransferReceiptResponse arrive(AuthenticatedUser user, long transferOrderId,
                                          TransferReceiptRequest request) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime arrivedAt = request.arrivedAt() != null ? request.arrivedAt() : now;
        if (arrivedAt.isAfter(now)) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG138");
        }
        TransferOrder order = lockOrder(transferOrderId);
        // FR 9.3.1 (review 05/12, X-05): goods cannot arrive before they were dispatched.
        if (order.getDispatchedAt() != null && arrivedAt.isBefore(order.getDispatchedAt())) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG370");
        }
        // Lecturer feedback 12/11: whoever holds the transfer's receiving task records it, a Branch Manager too.
        warehouseTasks.requireAssignee(user, TaskType.TRANSFER_RECEIVING, transferOrderId);
        TransferReconciliation.Arrival arrival = reconciliation.arrival(order);
        if (arrival.blockedCode() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, arrival.blockedCode());
        }
        GoodsReceiptNote receipt = receipts.save(GoodsReceiptNote.transfer(ReceiptType.TRANSFER_IN, transferOrderId,
                arrivedAt));
        saveExpected(receipt, arrival.uncovered());
        List<AttachmentUpload> photos = request.photos() == null ? List.of() : request.photos();
        attachments.attach(OwnerType.GOODS_RECEIPT_NOTE, receipt.getId(), photos, user.id());
        auditLog.save(AuditLog.record(ENTITY, transferOrderId, "TRANSFER_RECEIPT_ARRIVED", user.id(), null, null,
                Map.of("goods_receipt_note_id", receipt.getId()), now));
        auditLog.save(AuditLog.record(RECEIPT_ENTITY, receipt.getId(), RECEIPT_CREATED, user.id(), null, now));
        warehouseTasks.handOverToInspection(user, TaskType.TRANSFER_RECEIVING, transferOrderId, receipt.getId());
        return view(receipt);
    }

    // UC-76 Step 3_Return to source
    @Transactional
    @Override
    public TransferReceiptResponse arriveReturn(AuthenticatedUser user, long transferOrderId,
                                                TransferReturnRequest body) {
        TransferOrder order = lockOrder(transferOrderId);
        requireManager(user, order.getSourceStoreId());
        if (order.getStatus() != TransferOrderStatus.RECONCILING) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG29");
        }
        List<TransferOrderLine> parts = orderLines.findByTransferOrderIdOrderByProductId(transferOrderId);
        Set<Long> orderProducts = parts.stream().map(TransferOrderLine::getProductId).collect(Collectors.toSet());
        Map<Long, Product> catalog = products.findAllById(orderProducts).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
        // The source returns only what a coordinator decided (R-06), less the returns it already opened. Every
        // decision was capped by uncovered and is subtracted from it, so allowed never exceeds what is unresolved.
        Map<Long, Long> decided = new HashMap<>();
        orderLines.pendingReturnDecisions(transferOrderId)
                .forEach(row -> decided.merge(row.getProductId(), row.getQty(), Long::sum));
        Map<Long, Long> opened = new HashMap<>();
        orderLines.openReturnQty(transferOrderId).forEach(row -> opened.merge(row.getProductId(), row.getQty(), Long::sum));
        Map<Long, Integer> coming = new LinkedHashMap<>();
        for (int i = 0; i < body.lines().size(); i++) {
            TransferReturnRequest.Line line = body.lines().get(i);
            if (!orderProducts.contains(line.productId()) || coming.putIfAbsent(line.productId(), line.quantity()) != null) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG166", i + 1);
            }
            String sku = catalog.get(line.productId()).getSku();
            long decidedQty = decided.getOrDefault(line.productId(), 0L);
            if (decidedQty == 0) {
                // PM 23/11: returns to the source are no longer decided; only those decided before may still come.
                throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG345");
            }
            long allowed = decidedQty - opened.getOrDefault(line.productId(), 0L);
            if (line.quantity() > allowed) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG217", sku, Math.max(allowed, 0));
            }
        }
        return open(user, ReceiptType.RETURN_TO_SOURCE, transferOrderId, coming);
    }

    /** A receipt of the order waiting for inspection, each part expecting the given quantity. */
    private TransferReceiptResponse open(AuthenticatedUser user, ReceiptType type, long transferOrderId,
                                         Map<Long, Integer> expected) {
        LocalDateTime now = LocalDateTime.now(clock);
        GoodsReceiptNote receipt = receipts.save(GoodsReceiptNote.transfer(type, transferOrderId, now));
        saveExpected(receipt, expected);
        auditLog.save(AuditLog.record(ENTITY, transferOrderId, type == ReceiptType.TRANSFER_IN
                ? "TRANSFER_RECEIPT_ARRIVED" : "TRANSFER_RETURN_ARRIVED", user.id(), null, null,
                Map.of("goods_receipt_note_id", receipt.getId()), now));
        return view(receipt);
    }

    @Transactional(readOnly = true)
    @Override
    public TransferReceiptResponse receipt(AuthenticatedUser user, long transferOrderId, long receiptId) {
        TransferOrder order = orders.findById(transferOrderId)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG175"));
        GoodsReceiptNote receipt = receipts.findById(receiptId)
                .filter(found -> Objects.equals(found.getTransferOrderId(), transferOrderId))
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG132"));
        boolean allowed = user.role() == Role.STAFF
                ? tasks.findHistory(TaskType.INSPECTION, receiptId).stream().anyMatch(task ->
                task.getAssignedTo() == user.id() && task.getStatus() != WarehouseTaskStatus.CANCELLED)
                : storeScope.seesEveryStore(user) || isManagerOf(user, receivingStore(order, receipt));
        if (!allowed) {
            throw new BusinessException(HttpStatus.FORBIDDEN, "MSG05");
        }
        return view(receipt);
    }

    // UC-43
    @Transactional
    @Override
    public TransferReceiptResponse recordResult(AuthenticatedUser user, long transferOrderId, long receiptId,
                                                TransferReceiptResultRequest body) {
        TransferOrder order = requireNotClosed(lockOrder(transferOrderId));
        GoodsReceiptNote receipt = lockReceipt(transferOrderId, receiptId);
        warehouseTasks.requireAssignee(user, TaskType.INSPECTION, receiptId);
        if (!receipt.awaitsResult()) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG29");
        }
        List<GoodsReceiptNoteLine> lines = receiptLines.findByGoodsReceiptNoteIdOrderByIdAsc(receiptId);
        Map<Long, GoodsReceiptNoteLine> byProduct = lines.stream()
                .collect(Collectors.toMap(GoodsReceiptNoteLine::getProductId, Function.identity()));
        Map<Long, Product> parts = parts(lines);
        Map<Long, TransferReceiptResultRequest.Line> sent = new LinkedHashMap<>();
        for (int i = 0; i < body.lines().size(); i++) {
            TransferReceiptResultRequest.Line line = body.lines().get(i);
            if (!byProduct.containsKey(line.productId()) || sent.putIfAbsent(line.productId(), line) != null) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG166", i + 1);
            }
        }
        String missing = lines.stream().filter(line -> !sent.containsKey(line.getProductId()))
                .map(line -> parts.get(line.getProductId()).getSku()).collect(Collectors.joining(", "));
        if (!missing.isEmpty()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG167", missing);
        }
        // An open return, a return decision or a pending loss already claims what is still missing: a late receipt
        // may not count more.
        Map<Long, Long> claimed = new HashMap<>();
        Map<Long, TransferReconciliation.ReceiptLimit> caps = followUpCaps(order, receipt);
        if (receipt.getReceiptType() == ReceiptType.TRANSFER_IN) {
            orderLines.openReturnQty(transferOrderId)
                    .forEach(row -> claimed.merge(row.getProductId(), row.getQty(), Long::sum));
            reconciliation.pendingClaims(transferOrderId)
                    .forEach((productId, qty) -> claimed.merge(productId, qty, Long::sum));
        }
        for (GoodsReceiptNoteLine line : lines) {
            TransferReceiptResultRequest.Line result = sent.get(line.getProductId());
            // Damaged goods fill what is expected first, so excess is always goods that passed (excess <= passed).
            // PM 23/11 (test DC-0066): a transfer receipt may record more damaged units than were dispatched; the units
            // above the dispatch stay on the receipt only, so they are neither excess nor written off.
            boolean transferIn = receipt.getReceiptType() == ReceiptType.TRANSFER_IN;
            if (!transferIn && result.damagedQty() > line.getDocumentQty()) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG212", parts.get(line.getProductId()).getSku(),
                        line.getDocumentQty());
            }
            int damaged = Math.min(result.damagedQty(), line.getDocumentQty());
            // What arrived of this part; a wrong item is another part sent in its place and is never this part.
            int arrived = result.passedQty() + damaged;
            // Goods coming back can only be goods that left (BR-61): nothing above what is expected.
            if (receipt.getReceiptType() == ReceiptType.RETURN_TO_SOURCE && arrived > line.getDocumentQty()) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG220", parts.get(line.getProductId()).getSku(),
                        line.getDocumentQty());
            }
            if (claimed.getOrDefault(line.getProductId(), 0L) > 0 && arrived > line.getDocumentQty()) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG224", parts.get(line.getProductId()).getSku(),
                        line.getDocumentQty());
            }
            requireWithinReceiptLimit(line, caps, (long) result.passedQty() + result.damagedQty());
            // Review FE PR #44 R-01: delivered = passed + wrong item + damaged, as on a supplier receipt (BR-24).
            int wrongItem = result.wrongItemQty() == null ? 0 : result.wrongItemQty();
            line.record(line.getDocumentQty(), arrived + wrongItem, wrongItem, damaged, null, null, result.expiryDate());
            line.recordDamagedBeyond(result.damagedQty() - damaged);
            line.settleTransferExcess(Math.max(arrived - line.getDocumentQty(), 0));
        }
        LocalDateTime now = LocalDateTime.now(clock);
        InspectionNoteRules.requireWhenNeeded(lines, body.inspectionNote());
        receipt.submitResult(user.id(), null, text(body.inspectionNote()), now);
        warehouseTasks.submitResult(user, TaskType.INSPECTION, receiptId);
        notifications.notifyStoreManagers(
                receivingStore(order, receipt),
                "TRANSFER_RECEIPT_SUBMITTED",
                "Phiếu nhận hàng %s của lệnh điều chuyển %s đã có kết quả kiểm nhận và đang chờ xác nhận."
                        .formatted("PN-%04d".formatted(receiptId), "DC-%04d".formatted(transferOrderId)),
                "TRANSFER_ORDER",
                transferOrderId);
        return view(receipt);
    }

    // UC-44 Step 3_Return for recount
    @Transactional
    @Override
    public TransferReceiptResponse returnForRecount(AuthenticatedUser user, long transferOrderId, long receiptId,
                                                    RecountRequest body) {
        TransferOrder order = requireNotClosed(lockOrder(transferOrderId));
        GoodsReceiptNote receipt = lockReceipt(transferOrderId, receiptId);
        requireManager(user, receivingStore(order, receipt));
        if (receipt.getStatus() != GoodsReceiptNoteStatus.AWAITING_CONFIRMATION) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG29");
        }
        receipt.returnForRecount(body.reason().strip());
        long recorder = warehouseTasks.returnForRecount(TaskType.INSPECTION, receiptId);
        notifications.notify(recorder, "TRANSFER_RECEIPT_RECOUNT", "Phiếu nhận hàng #%d của phiếu chuyển kho #%d cần "
                .formatted(receiptId, transferOrderId) + "kiểm lại: " + body.reason().strip(), "GOODS_RECEIPT_NOTE",
                receiptId);
        return view(receipt);
    }

    /** Recheck even pre-existing receipts. Excess cannot bypass a partial late decision or redispatch. */
    private Map<Long, TransferReconciliation.ReceiptLimit> followUpCaps(TransferOrder order, GoodsReceiptNote receipt) {
        if (receipt.getReceiptType() != ReceiptType.TRANSFER_IN
                || order.getStatus() != TransferOrderStatus.RECONCILING) {
            return Map.of();
        }
        long id = order.getId();
        List<TransferOrderLine> parts = orderLines.findByTransferOrderIdOrderByProductId(id);
        return reconciliation.receiptLimits(order, parts, reconciliation.byProduct(id, parts));
    }

    private void requireWithinReceiptLimit(GoodsReceiptNoteLine line,
                                           Map<Long, TransferReconciliation.ReceiptLimit> caps, long quantity) {
        TransferReconciliation.ReceiptLimit limit = caps.get(line.getProductId());
        if (limit == null) return;
        int cap = Math.min(limit.receivable(), line.getDocumentQty());
        if (quantity > cap) {
            String sku = products.findById(line.getProductId()).orElseThrow().getSku();
            throw new BusinessException(HttpStatus.CONFLICT, "MSG392", sku, cap);
        }
    }

    // UC-44
    @Transactional
    @Override
    public TransferReceiptResponse confirm(AuthenticatedUser user, long transferOrderId, long receiptId) {
        TransferOrder order = requireNotClosed(lockOrder(transferOrderId));
        GoodsReceiptNote receipt = lockReceipt(transferOrderId, receiptId);
        long receivingStore = receivingStore(order, receipt);
        requireManager(user, receivingStore);
        if (receipt.getStatus() == GoodsReceiptNoteStatus.CONFIRMED) {
            return view(receipt);
        }
        if (receipt.getStatus() != GoodsReceiptNoteStatus.AWAITING_CONFIRMATION) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG29");
        }
        warehouseTasks.confirmResult(user, TaskType.INSPECTION, receiptId);
        List<GoodsReceiptNoteLine> lines = receiptLines.findByGoodsReceiptNoteIdOrderByIdAsc(receiptId).stream()
                .sorted(Comparator.comparing(GoodsReceiptNoteLine::getProductId)).toList();
        Map<Long, TransferReconciliation.ReceiptLimit> caps = followUpCaps(order, receipt);
        for (GoodsReceiptNoteLine line : lines) {
            requireWithinReceiptLimit(line, caps, (long) line.getPassedQty() + line.getDamagedQty());
        }
        Map<Long, List<LotQuantity>> inTransit = transitLots(order);
        List<SplitMovePosting> moves = new ArrayList<>();
        List<OutPosting> damaged = new ArrayList<>();
        for (GoodsReceiptNoteLine line : lines) {
            int arrived = arrivedOfPart(line);
            if (arrived == 0) {
                continue;
            }
            Map<StockStatus, Integer> into = new EnumMap<>(StockStatus.class);
            int passed = line.getPassedQty() - line.getExcessQty();
            List<LotQuantity> lots = takeTransit(inTransit, line.getProductId(), arrived);
            if (receipt.getReceiptType() == ReceiptType.TRANSFER_IN) {
                List<LotQuantity> passedLots = new ArrayList<>();
                List<LotQuantity> damagedLots = new ArrayList<>();
                int remainingPassed = passed;
                for (LotQuantity lot : lots) {
                    int good = Math.min(remainingPassed, lot.quantity());
                    if (good > 0) passedLots.add(new LotQuantity(lot.lotId(), good));
                    if (good < lot.quantity()) damagedLots.add(new LotQuantity(lot.lotId(), lot.quantity() - good));
                    remainingPassed -= good;
                }
                if (passed > 0) {
                    into.put(StockStatus.AVAILABLE, passed);
                    moves.add(new SplitMovePosting(line.getProductId(), receivingStore, StockStatus.IN_TRANSIT,
                            receivingStore, into, passedLots, MovementType.TRANSFER_RECEIPT,
                            SourceRef.goodsReceiptNote(receiptId), user.id(), null));
                }
                if (line.getDamagedQty() > 0) {
                    damaged.add(new OutPosting(receivingStore, line.getProductId(), StockStatus.IN_TRANSIT,
                            line.getDamagedQty(), damagedLots, MovementType.ADJUSTMENT,
                            SourceRef.goodsReceiptNote(receiptId), user.id(), "Hỏng khi nhận điều chuyển"));
                }
            } else {
                into.put(StockStatus.AVAILABLE, passed);
                into.put(StockStatus.DAMAGED, line.getDamagedQty());
                moves.add(new SplitMovePosting(line.getProductId(), order.getDestStoreId(), StockStatus.IN_TRANSIT,
                        receivingStore, into, lots, MovementType.TRANSFER_RECEIPT,
                        SourceRef.goodsReceiptNote(receiptId), user.id(), null));
            }
        }
        posting.moveToStatusesAll(moves);
        posting.takeOutAll(damaged);
        if (receipt.getReceiptType() == ReceiptType.TRANSFER_IN) {
            lines.forEach(line -> line.settleExcess(line.getExcessQty()));
        }
        order.invalidateDiscrepancyAcknowledgement();
        LocalDateTime now = LocalDateTime.now(clock);
        receipt.confirm(user.id(), now);
        receiptLines.flush();
        afterConfirmation(user, order, receipt, lines, now);
        return view(receipt);
    }

    /**
     * BR-68 excess goes to the source to confirm; BR-59 what is still missing opens the part's case for the
     * coordinators; the coordinator who created the order is told it can be reconciled and closed.
     */
    private void afterConfirmation(AuthenticatedUser user, TransferOrder order, GoodsReceiptNote receipt,
                                   List<GoodsReceiptNoteLine> lines, LocalDateTime now) {
        long id = order.getId();
        List<TransferOrderLine> parts = orderLines.findByTransferOrderIdOrderByProductId(id);
        Map<Long, Product> catalog = products.findAllById(parts.stream().map(TransferOrderLine::getProductId).toList())
                .stream().collect(Collectors.toMap(Product::getId, Function.identity()));
        Map<Long, TransferReconciliation.Part> figures = reconciliation.byProduct(id, parts);
        String excess = lines.stream().filter(line -> line.getExcessQty() > 0)
                .map(line -> catalog.get(line.getProductId()).getSku() + " x" + line.getExcessQty())
                .collect(Collectors.joining(", "));
        if (!excess.isEmpty()) {
            notifications.notifyOwners("TRANSFER_EXCESS_RECEIVED",
                    "Phiếu chuyển kho #%d nhận thừa %s, cần duyệt hàng thừa".formatted(id, excess), ENTITY, id);
        }
        Map<Long, DiscrepancyCase> opened = orders.findCases(id).stream()
                .collect(Collectors.toMap(DiscrepancyCase::getProductId, Function.identity()));
        // UC-76: what a later receipt or a return brought settles the part's case (BR-59, BR-61).
        ResolutionType settled = receipt.getReceiptType() == ReceiptType.TRANSFER_IN
                ? ResolutionType.LATE_DELIVERY_RECEIVED : ResolutionType.RECEIVED_BACK_AT_SOURCE;
        // C.2: the parts that will consume decisions. Their pending decisions are locked and read once, oldest first
        // per part, instead of once per receipt line.
        Set<Long> consuming = new LinkedHashSet<>();
        for (GoodsReceiptNoteLine line : lines) {
            if (opened.containsKey(line.getProductId()) && arrivedOfPart(line) > 0) {
                consuming.add(line.getProductId());
            }
        }
        Map<Long, Deque<DiscrepancyResolutionEvent>> pendingByPart = new HashMap<>();
        if (!consuming.isEmpty()) {
            Map<Long, Long> productOfCase = opened.values().stream()
                    .collect(Collectors.toMap(DiscrepancyCase::getId, DiscrepancyCase::getProductId));
            List<DiscrepancyResolutionEvent> decisions = settled == ResolutionType.RECEIVED_BACK_AT_SOURCE
                    ? events.findPendingReturnDecisionsForUpdateOfParts(id, consuming)
                    : events.findPendingForUpdateOfParts(id, consuming, settled);
            for (DiscrepancyResolutionEvent decision : decisions) {
                pendingByPart.computeIfAbsent(productOfCase.get(decision.getDiscrepancyCaseId()),
                        productId -> new ArrayDeque<>()).add(decision);
            }
        }
        for (GoodsReceiptNoteLine line : lines) {
            DiscrepancyCase shortage = opened.get(line.getProductId());
            int arrived = arrivedOfPart(line);
            if (shortage == null || arrived <= 0) {
                continue;
            }
            int remaining = arrived;
            {
                // R-06, PM 23/11: the pending return or late-delivery decisions are consumed, oldest first; a partial
                // arrival splits one. A line of the same part shares what the earlier lines left pending.
                Deque<DiscrepancyResolutionEvent> pending = pendingByPart.getOrDefault(line.getProductId(),
                        new ArrayDeque<>());
                while (!pending.isEmpty()) {
                    if (remaining == 0) {
                        break;
                    }
                    DiscrepancyResolutionEvent decision = pending.peekFirst();
                    if (decision.getQuantity() <= remaining) {
                        remaining -= decision.getQuantity();
                        decision.settle(receipt.getId(), user.id(), now);
                        pending.pollFirst();
                    } else {
                        decision.reduceTo(decision.getQuantity() - remaining);
                        events.save(confirmed(decision.getDiscrepancyCaseId(), settled, remaining, receipt, user, now));
                        remaining = 0;
                    }
                }
            }
            // Without a decision (a return opened before decisions were required) the receipt itself is the record.
            if (remaining > 0) {
                events.save(confirmed(shortage.getId(), settled, remaining, receipt, user, now));
            }
        }
        List<String> missing = new ArrayList<>();
        for (TransferOrderLine part : parts) {
            int unresolved = figures.get(part.getProductId()).shortage();
            if (unresolved > 0 && !opened.containsKey(part.getProductId())) {
                opened.put(part.getProductId(), cases.save(DiscrepancyCase.transfer(id, part.getProductId(), unresolved, now)));
                missing.add(catalog.get(part.getProductId()).getSku() + " x" + unresolved);
            }
        }
        if (receipt.getReceiptType() == ReceiptType.TRANSFER_IN) {
            // Review 23/11 R-01: a line counted above what was dispatched also gets a case, so the Owner can correct a
            // receiver miscount on it (the excess would otherwise be accepted on closing).
            Map<Long, TransferOrderLine> byProduct = parts.stream()
                    .collect(Collectors.toMap(TransferOrderLine::getProductId, Function.identity()));
            for (GoodsReceiptNoteLine line : lines) {
                TransferOrderLine part = byProduct.get(line.getProductId());
                int arrived = arrivedOfPart(line);
                // Wrong items on top of a full delivery do not displace any ordered units. A legacy open
                // receipt may still include a quantity already blocked by an earlier wrong delivery.
                int remaining = figures.get(line.getProductId()).shortage() - part.getAwaitingRedispatchQty();
                int substituted = Math.min(line.getWrongItemQty(),
                        Math.max(0, Math.min(line.getDocumentQty() - arrived, remaining)));
                part.recordArrival(arrived, substituted, figures.get(line.getProductId()).rules().latePending());
                if (line.getWrongItemQty() > 0 || line.getDamagedQty() > 0 || line.getExcessQty() > 0) {
                    DiscrepancyCase record = opened.get(line.getProductId());
                    if (record == null) {
                        record = cases.save(DiscrepancyCase.transfer(id, line.getProductId(), 0, now));
                        opened.put(line.getProductId(), record);
                    }
                    record.recordTransferCondition(line.getWrongItemQty(), line.getDamagedQty());
                }
            }
        }
        opened.values().stream().filter(DiscrepancyCase::isOpen)
                .filter(shortage -> shortage.getWrongItemQty() == 0 && shortage.getDamagedQty() == 0)
                .filter(shortage -> figures.get(shortage.getProductId()).shortage() == 0)
                .filter(shortage -> receipt.getReceiptType() != ReceiptType.TRANSFER_IN || lines.stream()
                        .noneMatch(line -> Objects.equals(line.getProductId(), shortage.getProductId())
                                && line.getExcessQty() > 0))
                .forEach(shortage -> shortage.close(ClosureType.ALL_SETTLED, null, user.id(), now));
        String wrong = lines.stream()
                .filter(line -> line.getWrongItemQty() > 0)
                .map(line -> catalog.get(line.getProductId()).getSku() + " x" + line.getWrongItemQty())
                .collect(Collectors.joining(", "));
        if (!wrong.isEmpty() && receipt.getReceiptType() == ReceiptType.TRANSFER_IN) {
            notifications.notifyStoreManagers(order.getSourceStoreId(), "TRANSFER_WRONG_ITEM",
                    ("Phiếu chuyển kho #%d giao sai %s. Xử lý hàng giao sai và xác nhận xuất bù trên lệnh "
                            + "khi đã gửi lại mã còn thiếu.").formatted(id, wrong),
                    ENTITY, id);
        }
        if (!missing.isEmpty()) {
            String message = "Phiếu chuyển kho #%d còn thiếu %s chưa có kết quả, cần xử lý chênh lệch"
                    .formatted(id, String.join(", ", missing));
            coordinators().stream().filter(coordinator -> coordinator.getId() != user.id()).forEach(coordinator ->
                    notifications.notify(coordinator.getId(), "TRANSFER_DISCREPANCY", message, ENTITY, id));
        }
        if (receipt.getReceiptType() == ReceiptType.TRANSFER_IN && order.getStatus() == TransferOrderStatus.IN_TRANSIT) {
            order.startReconciling();
            if (order.getCreatedBy() != user.id()) {
                notifications.notify(order.getCreatedBy(), "TRANSFER_RECEIVED",
                        "Phiếu chuyển kho #%d đã nhận hàng, cần đối soát và đóng phiếu".formatted(id), ENTITY, id);
            }
        }
        auditLog.save(AuditLog.record(ENTITY, id, "TRANSFER_RECEIPT_CONFIRMED", user.id(), null, null,
                Map.of("goods_receipt_note_id", receipt.getId(), "receipt_type", receipt.getReceiptType().name()),
                now));
    }

    private static DiscrepancyResolutionEvent confirmed(long caseId, ResolutionType type, int quantity,
                                                        GoodsReceiptNote receipt, AuthenticatedUser user,
                                                        LocalDateTime now) {
        DiscrepancyResolutionEvent event = DiscrepancyResolutionEvent.pending(caseId, type, quantity, receipt.getId(),
                null, user.id(), now);
        event.confirm(quantity, user.id(), now);
        return event;
    }

    /** BR-56: the Owners and the central warehouse Branch Managers. */
    private List<UserAccount> coordinators() {
        List<UserAccount> found = new ArrayList<>(users.findByRoleAndStatus(Role.OWNER, AccountStatus.ACTIVE));
        stores.findByIsCentralTrue().ifPresent(central -> found.addAll(users.findByRoleAndStoreIdAndStatus(
                Role.BRANCH_MANAGER, central.getId(), AccountStatus.ACTIVE)));
        return found;
    }

    /** The order's own lots in transit, FEFO then FIFO, read once for every part (BR-75). */
    private Map<Long, List<LotQuantity>> transitLots(TransferOrder order) {
        Map<Long, List<LotQuantity>> byPart = new LinkedHashMap<>();
        for (TransferOrderRepository.TransitLotOfPart lot : orders.findTransitLots(order.getId(),
                order.getDestStoreId())) {
            byPart.computeIfAbsent(lot.getProductId(), id -> new ArrayList<>())
                    .add(new LotQuantity(lot.getLotId(), (int) lot.getQuantity()));
        }
        return byPart;
    }

    private static List<LotQuantity> takeTransit(Map<Long, List<LotQuantity>> inTransit, long productId, int quantity) {
        List<LotQuantity> taken = new ArrayList<>();
        int left = quantity;
        for (LotQuantity lot : inTransit.getOrDefault(productId, List.of())) {
            if (left == 0) {
                break;
            }
            int take = Math.min(left, lot.quantity());
            taken.add(new LotQuantity(lot.lotId(), take));
            left -= take;
        }
        if (left > 0) {
            throw new IllegalStateException("transfer order has " + (quantity - left) + " of part " + productId
                    + " in transit, not " + quantity);
        }
        return taken;
    }

    private TransferOrder lockOrder(long id) {
        return orders.findByIdForUpdate(id).orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG175"));
    }

    private static TransferOrder requireNotClosed(TransferOrder order) {
        if (order.getStatus() == TransferOrderStatus.CLOSED) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG29");
        }
        return order;
    }

    private GoodsReceiptNote lockReceipt(long transferOrderId, long receiptId) {
        return receipts.findByIdForUpdate(receiptId)
                .filter(found -> Objects.equals(found.getTransferOrderId(), transferOrderId))
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG132"));
    }

    private static long receivingStore(TransferOrder order, GoodsReceiptNote receipt) {
        return receipt.getReceiptType() == ReceiptType.RETURN_TO_SOURCE ? order.getSourceStoreId()
                : order.getDestStoreId();
    }

    private static void requireManager(AuthenticatedUser user, long storeId) {
        if (!isManagerOf(user, storeId)) {
            throw new BusinessException(HttpStatus.FORBIDDEN, "MSG05");
        }
    }

    private void saveExpected(GoodsReceiptNote receipt, Map<Long, Integer> expected) {
        receiptLines.saveAll(expected.entrySet().stream().filter(entry -> entry.getValue() > 0)
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> GoodsReceiptNoteLine.transfer(receipt.getId(), entry.getKey(), entry.getValue())).toList());
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static boolean isManagerOf(AuthenticatedUser user, long storeId) {
        return user.role() == Role.BRANCH_MANAGER && Objects.equals(user.storeId(), storeId);
    }

    private Map<Long, Product> parts(List<GoodsReceiptNoteLine> lines) {
        return products.findAllById(lines.stream().map(GoodsReceiptNoteLine::getProductId).toList()).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
    }

    private TransferReceiptResponse view(GoodsReceiptNote receipt) {
        List<GoodsReceiptNoteLine> lines = receiptLines.findByGoodsReceiptNoteIdOrderByIdAsc(receipt.getId());
        Map<Long, Product> parts = parts(lines);
        TransferOrder transfer = orders.findById(receipt.getTransferOrderId()).orElseThrow();
        String delivererName = receipt.getReceiptType() == ReceiptType.TRANSFER_IN ? transfer.getDelivererName()
                : receipt.getDelivererName();
        String vehiclePlateNo = receipt.getReceiptType() == ReceiptType.TRANSFER_IN ? transfer.getVehiclePlateNo()
                : receipt.getVehiclePlateNo();
        Long createdBy = auditLog.findByEntityTypeAndEntityIdAndActionInOrderByOccurredAtDescIdDesc(RECEIPT_ENTITY,
                receipt.getId(), List.of(RECEIPT_CREATED)).stream().findFirst().map(AuditLog::getActorId).orElse(null);
        String createdByName = createdBy == null ? null
                : users.findById(createdBy).map(UserAccount::getFullName).orElse(null);
        Long recordedBy = receipt.getRecordedBy();
        String recordedByName = recordedBy == null ? null
                : users.findById(recordedBy).map(UserAccount::getFullName).orElse(null);
        Long confirmedBy = receipt.getConfirmedBy();
        String confirmedByName = confirmedBy == null ? null
                : users.findById(confirmedBy).map(UserAccount::getFullName).orElse(null);
        return new TransferReceiptResponse(receipt.getId(), receipt.getTransferOrderId(), receipt.getReceiptType(),
                receipt.getStatus(), receipt.getDeliveryDocumentNo(), receipt.getDeliveryDocumentDate(),
                delivererName, vehiclePlateNo, receipt.getArrivedAt(), createdBy,
                createdByName, recordedBy, recordedByName, receipt.getSubmittedAt(), receipt.getInspectionNote(),
                receipt.getRecountReason(), confirmedBy, confirmedByName, receipt.getConfirmedAt(),
                lines.stream().map(line -> {
                    Product part = parts.get(line.getProductId());
                    return new TransferReceiptResponse.Line(part.getId(), part.getSku(), part.getPartName(),
                            part.getBaseUnit(), line.getDocumentQty(), line.getDeliveredQty(), line.getPassedQty(),
                            line.getWrongItemQty(), line.getDamagedQty(), line.getExcessQty(), line.getId(), line.getExpiryDate(), line.getExcessDecision(),
                            line.getDamagedBeyondQty());
                }).toList(), attachments.list(OwnerType.GOODS_RECEIPT_NOTE, receipt.getId()));
    }

    /**
     * Units of the line's own part that leave IN_TRANSIT on confirmation: passed and damaged, less the excess that was
     * never in transit (BR-68). Wrong items are another part sent in its place, so they stay out and the part stays
     * unresolved for the coordinators (BR-59, BR-60).
     */
    private static int arrivedOfPart(GoodsReceiptNoteLine line) {
        return line.getPassedQty() + line.getDamagedQty() - line.getExcessQty();
    }
}
