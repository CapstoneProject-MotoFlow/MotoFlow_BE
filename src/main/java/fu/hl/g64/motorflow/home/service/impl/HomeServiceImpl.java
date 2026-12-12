package fu.hl.g64.motorflow.home.service.impl;

import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.adjustment.entity.enums.AdjustmentRequestStatus;
import fu.hl.g64.motorflow.adjustment.repository.AdjustmentRequestRepository;
import fu.hl.g64.motorflow.discrepancy.repository.DiscrepancyCaseRepository;
import fu.hl.g64.motorflow.home.dto.HomeResponse;
import fu.hl.g64.motorflow.home.dto.HomeShortcut;
import fu.hl.g64.motorflow.inventory.entity.enums.StockCountStatus;
import fu.hl.g64.motorflow.inventory.repository.StockCountRepository;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.operation.repository.NotificationRepository;
import fu.hl.g64.motorflow.operation.repository.WarehouseTaskRepository;
import fu.hl.g64.motorflow.receivable.repository.PaymentRepository;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteLineRepository;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteRepository;
import fu.hl.g64.motorflow.receiving.repository.PurchaseOrderRepository;
import fu.hl.g64.motorflow.sales.repository.SalesOrderRepository;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.Store;
import fu.hl.g64.motorflow.store.entity.enums.StoreStatus;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import fu.hl.g64.motorflow.transfer.entity.enums.ReplenishmentRequestStatus;
import fu.hl.g64.motorflow.transfer.entity.enums.TransferOrderStatus;
import fu.hl.g64.motorflow.transfer.repository.ReplenishmentRequestRepository;
import fu.hl.g64.motorflow.transfer.repository.TransferOrderRepository;
import fu.hl.g64.motorflow.home.service.HomeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class HomeServiceImpl implements HomeService {

    private final NotificationRepository notifications;
    private final UserAccountRepository users;
    private final StoreRepository stores;
    private final AdjustmentRequestRepository adjustments;
    private final GoodsReceiptNoteRepository receipts;
    private final GoodsReceiptNoteLineRepository receiptLines;
    private final StockCountRepository stockCounts;
    private final PurchaseOrderRepository purchaseOrders;
    private final ReplenishmentRequestRepository replenishments;
    private final TransferOrderRepository transfers;
    private final DiscrepancyCaseRepository discrepancies;
    private final SalesOrderRepository salesOrders;
    private final PaymentRepository payments;
    private final WarehouseTaskRepository tasks;

    @Transactional(readOnly = true)
    @Override
    public HomeResponse home(AuthenticatedUser user) {
        Store store = user.storeId() == null ? null : stores.findById(user.storeId()).orElse(null);
        return new HomeResponse(user.role(), user.storeId(), store == null ? null : store.getStoreName(),
                switch (user.role()) {
                    case ADMIN -> null;
                    case OWNER, BRANCH_MANAGER, STAFF -> new HomeResponse.Notifications(
                            notifications.countByRecipientIdAndIsReadFalse(user.id()),
                            notifications.findTop5ByRecipientIdAndIsReadFalseOrderByCreatedAtDescIdDesc(user.id()).stream()
                                    .map(HomeResponse.NotificationItem::from).toList());
                },
                shortcuts(user).entrySet().stream()
                        .map(entry -> new HomeResponse.Shortcut(entry.getKey(), entry.getValue())).toList());
    }

    /** In the order of {@link HomeShortcut}. */
    private Map<HomeShortcut, Long> shortcuts(AuthenticatedUser user) {
        Map<HomeShortcut, Long> counts = new EnumMap<>(HomeShortcut.class);
        switch (user.role()) {
            case ADMIN -> {
                UserAccountRepository.HomeCounts summary = users.countHomeSummary();
                counts.put(HomeShortcut.LOCKED_ACCOUNTS, summary.getLocked());
                counts.put(HomeShortcut.TEMPORARY_PASSWORD_ACCOUNTS, summary.getTemporaryPassword());
                counts.put(HomeShortcut.PLANNED_STORES, stores.countByStatus(StoreStatus.PLANNED));
            }
            case OWNER -> {
                counts.put(HomeShortcut.ADJUSTMENTS_AWAITING_APPROVAL,
                        adjustments.countByStatus(AdjustmentRequestStatus.PENDING));
                counts.put(HomeShortcut.EXCESS_AWAITING_DECISION, receiptLines.countReceiptsAwaitingExcessDecision());
                counts.put(HomeShortcut.STOCK_COUNTS_AWAITING_APPROVAL,
                        stockCounts.countByStatus(StockCountStatus.AWAITING_APPROVAL));
                counts.put(HomeShortcut.REPLENISHMENTS_AWAITING_COORDINATION,
                        replenishments.countByStatus(ReplenishmentRequestStatus.AWAITING_COORDINATION));
            }
            case BRANCH_MANAGER -> {
                branchManagerShortcuts(user.storeId(), counts);
                // Work the Branch Manager took on themself (UC-86, MSG40), only when there is some.
                assignedTasks(user.id()).forEach((shortcut, count) -> {
                    if (count > 0) {
                        counts.put(shortcut, count);
                    }
                });
            }
            case STAFF -> counts.putAll(assignedTasks(user.id()));
        }
        return counts;
    }

    /** Tasks given to the user and not started on yet, by type (SCR-31). */
    private Map<HomeShortcut, Long> assignedTasks(long userId) {
        Map<TaskType, Long> byType = new EnumMap<>(TaskType.class);
        tasks.countAssignedByType(userId).forEach(row -> byType.put((TaskType) row[0], (Long) row[1]));
        Map<HomeShortcut, Long> counts = new EnumMap<>(HomeShortcut.class);
        counts.put(HomeShortcut.PICKING_TASKS, byType.getOrDefault(TaskType.PICKING, 0L));
        counts.put(HomeShortcut.INSPECTION_TASKS, byType.getOrDefault(TaskType.INSPECTION, 0L));
        counts.put(HomeShortcut.DISPATCH_PREPARATION_TASKS, byType.getOrDefault(TaskType.DISPATCH_PREPARATION, 0L));
        counts.put(HomeShortcut.COUNTING_TASKS, byType.getOrDefault(TaskType.COUNTING, 0L));
        return counts;
    }

    private void branchManagerShortcuts(long storeId, Map<HomeShortcut, Long> counts) {
        SalesOrderRepository.HomeCounts orderCounts = salesOrders.countHomeWork(storeId);
        counts.put(HomeShortcut.ORDERS_TO_ASSIGN, orderCounts.getToAssign());
        counts.put(HomeShortcut.ORDERS_AWAITING_CONFIRMATION, orderCounts.getAwaitingConfirmation());
        counts.put(HomeShortcut.ORDERS_AWAITING_COMPLETION, orderCounts.getAwaitingCompletion());
        counts.put(HomeShortcut.PAYMENTS_AWAITING_VERIFICATION, payments.countUnverifiedAtStore(storeId));

        GoodsReceiptNoteRepository.HomeCounts receiptCounts = receipts.countHomeWork(storeId);
        counts.put(HomeShortcut.RECEIPTS_TO_ASSIGN, receiptCounts.getToAssign());
        counts.put(HomeShortcut.RECEIPTS_AWAITING_CONFIRMATION, receiptCounts.getAwaitingConfirmation());
        counts.put(HomeShortcut.TRANSFERS_AWAITING_DISPATCH,
                transfers.countBySourceStoreIdAndStatus(storeId, TransferOrderStatus.AWAITING_DISPATCH));
        counts.put(HomeShortcut.OPEN_DISCREPANCIES, discrepancies.countOpenSupplierCasesAtStore(storeId));
        Object[] work = purchaseOrders.branchWorkCounts(storeId).get(0);
        counts.put(HomeShortcut.PURCHASE_ORDERS_TO_ASSIGN, number(work[0]));
        counts.put(HomeShortcut.STOCK_COUNTS_OPEN, number(work[1]));
        if (stores.findById(storeId).map(Store::isCentral).orElse(false)) {
            // The central-warehouse Branch Manager coordinates replenishment with Owner (BR-56).
            counts.put(HomeShortcut.REPLENISHMENTS_AWAITING_COORDINATION,
                    replenishments.countByStatus(ReplenishmentRequestStatus.AWAITING_COORDINATION));
        } else {
            counts.put(HomeShortcut.REPLENISHMENTS_OPEN, number(work[2]));
        }
    }

    private static long number(Object value) {
        return ((Number) value).longValue();
    }
}
