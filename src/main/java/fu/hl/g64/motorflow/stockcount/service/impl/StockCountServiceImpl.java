package fu.hl.g64.motorflow.stockcount.service.impl;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.entity.enums.PartCategoryStatus;
import fu.hl.g64.motorflow.catalog.repository.PartCategoryRepository;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.common.dto.PageResponse;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.inventory.dto.LotAdjustPosting;
import fu.hl.g64.motorflow.inventory.dto.NewLotPosting;
import fu.hl.g64.motorflow.inventory.entity.InventoryPeriod;
import fu.hl.g64.motorflow.inventory.entity.StockCount;
import fu.hl.g64.motorflow.inventory.entity.StockCountLine;
import fu.hl.g64.motorflow.inventory.entity.StockCountRequest;
import fu.hl.g64.motorflow.inventory.entity.StockCountRequestProduct;
import fu.hl.g64.motorflow.inventory.entity.StockMovement.SourceRef;
import fu.hl.g64.motorflow.inventory.entity.enums.CountType;
import fu.hl.g64.motorflow.inventory.entity.enums.LotSourceType;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.inventory.entity.enums.ScopeType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockCountRequestStatus;
import fu.hl.g64.motorflow.inventory.entity.enums.StockCountStatus;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.inventory.helper.DefectiveArea;
import fu.hl.g64.motorflow.inventory.helper.InventoryPeriods;
import fu.hl.g64.motorflow.inventory.repository.LotBalanceRepository.CountedLot;
import fu.hl.g64.motorflow.inventory.repository.LotBalanceRepository;
import fu.hl.g64.motorflow.inventory.repository.StockBalanceRepository;
import fu.hl.g64.motorflow.inventory.repository.StockCountLineRepository;
import fu.hl.g64.motorflow.inventory.repository.StockCountRepository;
import fu.hl.g64.motorflow.inventory.repository.StockCountRequestProductRepository;
import fu.hl.g64.motorflow.inventory.repository.StockCountRequestRepository;
import fu.hl.g64.motorflow.inventory.service.InventoryPostingService;
import fu.hl.g64.motorflow.operation.entity.WarehouseTask;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.operation.entity.enums.WarehouseTaskStatus;
import fu.hl.g64.motorflow.operation.repository.WarehouseTaskRepository;
import fu.hl.g64.motorflow.operation.service.NotificationService;
import fu.hl.g64.motorflow.operation.service.WarehouseTaskService;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.stockcount.dto.CountRequestResponse;
import fu.hl.g64.motorflow.stockcount.dto.StockCountApproveRequest;
import fu.hl.g64.motorflow.stockcount.dto.StockCountCancelRequest;
import fu.hl.g64.motorflow.stockcount.dto.StockCountConfirmRequest;
import fu.hl.g64.motorflow.stockcount.dto.StockCountCreateRequest;
import fu.hl.g64.motorflow.stockcount.dto.StockCountDetailResponse;
import fu.hl.g64.motorflow.stockcount.dto.StockCountFilter;
import fu.hl.g64.motorflow.stockcount.dto.StockCountLinesSaveRequest;
import fu.hl.g64.motorflow.stockcount.dto.StockCountListResponse;
import fu.hl.g64.motorflow.stockcount.dto.StockCountRecountRequest;
import fu.hl.g64.motorflow.stockcount.dto.StockCountSubmitRequest;
import fu.hl.g64.motorflow.stockcount.helper.StockCountAccess.Viewer;
import fu.hl.g64.motorflow.stockcount.helper.StockCountAccess;
import fu.hl.g64.motorflow.stockcount.helper.OpeningBalances;
import fu.hl.g64.motorflow.stockcount.helper.StockCountMapper;
import fu.hl.g64.motorflow.stockcount.service.CountSheetService;
import fu.hl.g64.motorflow.stockcount.service.StockCountService;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * UC-90 to UC-95. Each method region names the worker that owns it; a worker adds private helpers inside its own
 * region and new fields or imports at the end of their block.
 */
@Service
@RequiredArgsConstructor
public class StockCountServiceImpl implements StockCountService {

    /** SC-1: a count not approved or cancelled yet. */
    private static final List<StockCountStatus> UNFINISHED = List.of(StockCountStatus.DRAFT,
            StockCountStatus.COUNTING, StockCountStatus.AWAITING_APPROVAL);

    private final StockCountRepository counts;
    private final StockCountLineRepository lines;
    private final StockCountRequestRepository requests;
    private final StockCountRequestProductRepository requestProducts;
    private final LotBalanceRepository lotBalances;
    private final StockBalanceRepository stockBalances;
    private final ProductRepository products;
    private final PartCategoryRepository categories;
    private final StoreRepository stores;
    private final WarehouseTaskRepository tasks;
    private final InventoryPeriods inventoryPeriods;
    private final InventoryPostingService posting;
    private final OpeningBalances openingBalances;
    private final WarehouseTaskService warehouseTasks;
    private final NotificationService notifications;
    private final CountSheetService countSheets;
    private final StockCountAccess access;
    private final StockCountMapper mapper;
    private final Clock clock;

    // region getPrefill (owner: Y)
    @Override
    @Transactional(readOnly = true)
    public CountRequestResponse getPrefill(AuthenticatedUser user, long requestId) {
        StockCountRequest request = access.loadRequest(requestId);
        access.requireManagerOf(user, request.getStoreId());
        if (!request.isPending()) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG233");
        }
        return mapper.toRequest(request);
    }
    // endregion

    // region create (owner: Y)
    @Override
    @Transactional
    public StockCountDetailResponse create(AuthenticatedUser user, StockCountCreateRequest request) {
        if (user.storeId() == null) { // the Owner has no warehouse
            throw new BusinessException(HttpStatus.FORBIDDEN, "MSG05");
        }
        access.requireManagerOf(user, user.storeId());
        long storeId = user.storeId();
        // FOR UPDATE: postings read this row FOR SHARE, so nothing moves in the warehouse until this count is saved
        // (MSG244, MSG301), and no other count is created alongside, so two counts never share a part (MSG230).
        stores.findForUpdateById(storeId).orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG05"));
        LocalDate today = LocalDate.now(clock);
        if (request.countDate().isAfter(today.withDayOfMonth(today.lengthOfMonth()))) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG232");
        }
        if (request.countType() == CountType.OPENING) {
            return createOpening(user, storeId, request);
        }
        // An opening count covers the whole warehouse, whose lines are only entered while counting.
        if (counts.existsByStoreIdAndCountTypeAndStatusIn(storeId, CountType.OPENING, UNFINISHED)) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG304");
        }
        if (request.countDate().withDayOfMonth(1).equals(today.withDayOfMonth(1))) {
            inventoryPeriods.openIfMissing(request.countDate());
        }
        Long periodId = inventoryPeriods.findFor(request.countDate()).filter(InventoryPeriod::isOpen)
                .map(InventoryPeriod::getId).orElseThrow(() -> new BusinessException(HttpStatus.CONFLICT, "MSG232"));

        List<Long> productIds = request.productIds() == null ? List.of() : request.productIds();
        Long partCategoryId = request.partCategoryId();
        String scopeNote = request.scopeNote() == null || request.scopeNote().isBlank() ? null
                : request.scopeNote().strip();
        StockCountRequest answered = null;
        if (request.stockCountRequestId() != null) {
            answered = access.lockRequest(request.stockCountRequestId());
            access.requireManagerOf(user, answered.getStoreId());
            if (!answered.isPending()) {
                throw new BusinessException(HttpStatus.CONFLICT, "MSG233");
            }
            Set<Long> requested = requestProducts.findByStockCountRequestIdOrderByProductId(answered.getId()).stream()
                    .map(StockCountRequestProduct::getProductId).collect(Collectors.toSet());
            if (request.countType() != CountType.CYCLE || request.scopeType() != answered.getScopeType()
                    || !Objects.equals(scopeNote, answered.getScopeNote())
                    || !Objects.equals(partCategoryId, answered.getPartCategoryId())
                    || !requested.equals(new HashSet<>(productIds))) {
                throw new BusinessException(HttpStatus.CONFLICT, "MSG234");
            }
        }
        validateScope(storeId, request.scopeType(), scopeNote, partCategoryId, productIds);
        requireNoPartOnAnotherCount(storeId, countSheets.partsInScope(storeId, request.scopeType(), scopeNote,
                partCategoryId, productIds));

        LocalDateTime now = LocalDateTime.now(clock);
        StockCount count = counts.save(StockCount.create(storeId, periodId, answered == null ? null : answered.getId(),
                request.countType(), request.countDate(), request.scopeType(), scopeNote, partCategoryId, user.id(), now));
        if (countSheets.buildLines(count, productIds).isEmpty()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG268");
        }
        if (answered != null) {
            answered.markDone();
        }
        return mapper.toDetail(count, StockCountAccess.Viewer.MANAGER);
    }

    /**
     * SC-1 (PM 19/11): several counts of a warehouse may be unfinished at once, but a part is on one of them only;
     * otherwise approving both would adjust its stock twice. MSG230 names the first such count and up to 3 of its SKUs.
     */
    private void requireNoPartOnAnotherCount(long storeId, List<Long> parts) {
        if (parts.isEmpty()) {
            return;
        }
        List<Object[]> taken = lines.findPartsOnCounts(storeId, UNFINISHED, parts);
        if (taken.isEmpty()) {
            return;
        }
        long countId = ((Number) taken.getFirst()[1]).longValue();
        // Only the parts on that count, so that MSG230 never names a part under a count that does not hold it.
        List<Long> partIds = taken.stream().filter(row -> ((Number) row[1]).longValue() == countId)
                .map(row -> ((Number) row[0]).longValue()).toList();
        Map<Long, String> skus = products.findAllById(partIds.subList(0, Math.min(3, partIds.size()))).stream()
                .collect(Collectors.toMap(Product::getId, Product::getSku));
        String named = partIds.stream().limit(3).map(skus::get).collect(Collectors.joining(", "));
        if (partIds.size() > 3) {
            named += " và %d phụ tùng khác".formatted(partIds.size() - 3);
        }
        throw new BusinessException(HttpStatus.CONFLICT, "MSG230", named, "#" + countId);
    }

    /**
     * UC-96, BR-86: an opening count of a warehouse that has no stock movement yet (MSG244). It covers the whole
     * warehouse and starts with no line: the counter enters one line per part and expiry date. It belongs to no
     * period (the schema requires it), but its date must fall in a month that is not closed (MSG232), where its
     * opening balances are posted on approval.
     */
    private StockCountDetailResponse createOpening(AuthenticatedUser user, long storeId,
                                                   StockCountCreateRequest request) {
        if (request.scopeType() != ScopeType.WHOLE || request.scopeNote() != null && !request.scopeNote().isBlank()
                || request.partCategoryId() != null || request.productIds() != null && !request.productIds().isEmpty()
                || request.stockCountRequestId() != null) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG02");
        }
        // The opening count covers the whole warehouse, so no other count may be unfinished.
        if (counts.existsByStoreIdAndStatusIn(storeId, UNFINISHED)) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG304");
        }
        openingBalances.requireNoMovement(storeId);
        openingBalances.requireMonthOpen(request.countDate());
        StockCount count = counts.save(StockCount.create(storeId, null, null, CountType.OPENING,
                request.countDate(), ScopeType.WHOLE, null, null, user.id(), LocalDateTime.now(clock)));
        return mapper.toDetail(count, StockCountAccess.Viewer.MANAGER);
    }

    /** MSG02 for a scope that does not fit its type, MSG242 for a part that does not exist. */
    private void validateScope(long storeId, ScopeType scopeType, String scopeNote, Long partCategoryId,
                               List<Long> productIds) {
        boolean bad = switch (scopeType) {
            case WHOLE -> !productIds.isEmpty() || scopeNote != null || partCategoryId != null;
            case AREA -> !productIds.isEmpty() || scopeNote == null || partCategoryId != null
                    || !(DefectiveArea.is(scopeNote)
                    || stockBalances.findStorageAreas(storeId).contains(scopeNote));
            case PRODUCTS -> productIds.isEmpty() || new HashSet<>(productIds).size() != productIds.size()
                    || scopeNote != null || partCategoryId != null;
            case CATEGORY -> !productIds.isEmpty() || scopeNote != null || partCategoryId == null
                    || !countableCategory(partCategoryId);
        };
        if (bad) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG02");
        }
        if (products.findAllById(productIds).size() != productIds.size()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG242");
        }
    }

    /** A count or request may name only a category that exists and is still in use. */
    private boolean countableCategory(long partCategoryId) {
        boolean active = categories.findById(partCategoryId)
                .filter(category -> category.getStatus() == PartCategoryStatus.ACTIVE)
                .isPresent();
        if (!active) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG269");
        }
        return true;
    }
    // endregion

    // region getStockCounts (owner: X)
    @Override
    @Transactional(readOnly = true)
    public StockCountListResponse getStockCounts(AuthenticatedUser user, StockCountFilter filter, Pageable pageable) {
        Long storeId = filter.storeId();
        Long counterId = null;
        if (user.role() == Role.BRANCH_MANAGER) {
            Long own = user.storeId();
            access.requireManagerOf(user, storeId != null ? storeId : own != null ? own : -1L);
            storeId = own;
        } else if (user.role() == Role.STAFF) {
            counterId = user.id();
        }
        Page<Object[]> found = counts.search(storeId, filter.countType(), filter.status(), filter.from(),
                filter.to(), counterId, pageable);
        List<Long> ids = found.stream().map(row -> ((StockCount) row[0]).getId()).toList();
        Map<Long, int[]> lineTally = listLineTally(ids);
        Map<Long, List<String>> counterNames = listCounterNames(ids);
        Map<Long, BigDecimal> differenceValues = user.role() == Role.OWNER ? listDifferenceValues(ids) : Map.of();
        List<StockCountListResponse.Row> rows = found.stream().map(row -> {
            StockCount c = (StockCount) row[0];
            boolean awaitingOrCompleted = c.getStatus() == StockCountStatus.AWAITING_APPROVAL
                    || c.getStatus() == StockCountStatus.COMPLETED;
            boolean withDifferences = user.role() != Role.STAFF && awaitingOrCompleted;
            int[] tally = lineTally.getOrDefault(c.getId(), new int[2]);
            return new StockCountListResponse.Row(c.getId(), c.getStoreId(), (String) row[1], c.getCountType(),
                    c.getCountDate(), c.getScopeType(), c.getScopeNote(), c.getStatus(),
                    c.getStockCountRequestId(), c.getCreatedAt(), c.getConfirmedAt(), tally[0],
                    counterNames.getOrDefault(c.getId(), List.of()),
                    withDifferences ? tally[1] : null,
                    withDifferences && user.role() == Role.OWNER ? differenceValues.get(c.getId()) : null);
        }).toList();
        List<CountRequestResponse> pending = user.role() == Role.BRANCH_MANAGER
                ? mapper.toRequests(requests.search(storeId, StockCountRequestStatus.PENDING)) : List.of();
        return new StockCountListResponse(PageResponse.of(found, rows), pending);
    }

    /** [lines, lines needing approval] by count id, from one query; no query for an empty page. */
    private Map<Long, int[]> listLineTally(List<Long> ids) {
        Map<Long, int[]> tally = new HashMap<>();
        if (ids.isEmpty()) {
            return tally;
        }
        for (Object[] row : lines.countLinesByCount(ids)) {
            tally.put((Long) row[0], new int[] {((Number) row[1]).intValue(), ((Number) row[2]).intValue()});
        }
        return tally;
    }

    /** Sorted full names of the counting task holders by count id, from one query; no query for an empty page. */
    private Map<Long, List<String>> listCounterNames(List<Long> ids) {
        Map<Long, List<String>> names = new HashMap<>();
        if (ids.isEmpty()) {
            return names;
        }
        for (Object[] row : tasks.counterNamesByCount(ids)) {
            names.computeIfAbsent((Long) row[0], id -> new ArrayList<>()).add((String) row[1]);
        }
        names.values().forEach(list -> list.sort(Comparator.naturalOrder()));
        return names;
    }

    /**
     * Value of the differences by count id at each part's current moving average, each line rounded to whole money
     * as the detail screen does; parts without an average are skipped. One query; no query for an empty page.
     */
    private Map<Long, BigDecimal> listDifferenceValues(List<Long> ids) {
        Map<Long, BigDecimal> values = new HashMap<>();
        if (ids.isEmpty()) {
            return values;
        }
        for (Object[] row : lines.differencesWithCostByCount(ids)) {
            BigDecimal cost = (BigDecimal) row[2];
            if (cost != null) {
                BigDecimal value = cost.multiply(BigDecimal.valueOf(((Number) row[1]).longValue()))
                        .setScale(0, RoundingMode.HALF_UP);
                values.merge((Long) row[0], value, BigDecimal::add);
            }
        }
        return values;
    }
    // endregion

    // region getStockCount (owner: X)
    @Override
    @Transactional(readOnly = true)
    public StockCountDetailResponse getStockCount(AuthenticatedUser user, long id) {
        StockCount count = access.loadCount(id);
        return mapper.toDetail(count, access.viewerOf(user, count));
    }
    // endregion

    // region cancel (owner: X)
    @Override
    @Transactional
    public StockCountDetailResponse cancel(AuthenticatedUser user, long id, StockCountCancelRequest request) {
        StockCount count = access.lockCount(id);
        access.requireManagerOf(user, count.getStoreId());
        if (count.getStatus() != StockCountStatus.DRAFT && count.getStatus() != StockCountStatus.COUNTING) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG235");
        }
        if (count.wasConfirmed()) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG243");
        }
        count.cancel(user.id(), request.reason().strip(), LocalDateTime.now(clock));
        warehouseTasks.cancelForDocument(TaskType.COUNTING, id);
        if (count.getStockCountRequestId() != null
                || lines.findByStockCountIdOrderByProductIdAscExpiryDateAscIdAsc(id).stream()
                        .anyMatch(line -> line.getCountedQty() != null)) {
            notifications.notifyOwners("STOCK_COUNT_CANCELLED",
                    "Quản lý đã hủy phiếu kiểm kê #%d của cửa hàng %s.".formatted(id,
                            stores.findById(count.getStoreId()).orElseThrow().getStoreName()),
                    "STOCK_COUNT", id);
        }
        return mapper.toDetail(count, StockCountAccess.Viewer.MANAGER);
    }
    // endregion

    // region start (owner: Y)
    @Override
    @Transactional
    public StockCountDetailResponse start(AuthenticatedUser user, long id) {
        StockCount count = access.lockCount(id);
        access.requireCounter(user, count);
        if (count.getStatus() != StockCountStatus.DRAFT && count.getStatus() != StockCountStatus.COUNTING) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG235");
        }
        requireCountDateReached(count);
        if (count.needsBookQuantities()) {
            countSheets.captureBookQuantities(count,
                    lines.findByStockCountIdOrderByProductIdAscExpiryDateAscIdAsc(count.getId()));
            count.startCounting(LocalDateTime.now(clock));
        }
        return mapper.toDetail(count, access.viewerOf(user, count));
    }
    // endregion

    // region saveLines (owner: Y)
    @Override
    @Transactional
    public StockCountDetailResponse saveLines(AuthenticatedUser user, long id, StockCountLinesSaveRequest request) {
        StockCount count = access.lockCount(id);
        requireRecording(user, count, request.expectedCountingRound());
        recordLines(user, count, request.lines());
        return mapper.toDetail(count, access.viewerOf(user, count));
    }

    /** SC-9, then SC-6 unless the count is being counted and the result was not sent yet. */
    private void requireRecording(AuthenticatedUser user, StockCount count, Integer expectedCountingRound) {
        WarehouseTask task = access.requireCounter(user, count);
        if (count.getStatus() != StockCountStatus.COUNTING || count.needsBookQuantities()
                || task.getStatus() != WarehouseTaskStatus.ASSIGNED) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG235");
        }
        // Under the count lock, even an empty submit must prove which recount it belongs to.
        // Older requests without a round can only refer to the initial count.
        if (count.getCountingRound() != (expectedCountingRound == null ? 0 : expectedCountingRound)) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG391");
        }
    }

    /** SC-8 for a line of another count, a quantity below 0, or a line other than the recounted ones. */
    private void recordLines(AuthenticatedUser user, StockCount count, List<StockCountLinesSaveRequest.Line> sent) {
        if (sent == null || sent.isEmpty()) {
            return;
        }
        Map<Long, StockCountLine> own = lines.findByStockCountIdOrderByProductIdAscExpiryDateAscIdAsc(count.getId())
                .stream().collect(Collectors.toMap(StockCountLine::getId, Function.identity()));
        boolean recounting = own.values().stream().anyMatch(StockCountLine::isRecountRequested);
        // Opening replacements compare line IDs. An in-place edit would leave those IDs unchanged.
        if (count.getCountType() == CountType.OPENING && !recounting) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG235");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        for (StockCountLinesSaveRequest.Line item : sent) {
            StockCountLine line = own.get(item.lineId());
            var expected = item.expected();
            // The parent count is locked for both draft saves and final submission.
            if (expected != null && (line == null
                    || !java.util.Objects.equals(expected.countedQty(), line.getCountedQty())
                    || expected.damagedQty() != line.getDamagedQty()
                    || expected.recountRequested() != line.isRecountRequested())) {
                throw new BusinessException(HttpStatus.CONFLICT, "MSG391");
            }
            int damaged = keptDamaged(line, item);
            if (line == null || (item.countedQty() != null && item.countedQty() < 0) || damaged < 0
                    || (recounting && !line.isRecountRequested())) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG237");
            }
            if (item.countedQty() != null && damaged > item.countedQty()) {
                throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG266");
            }
        }
        for (StockCountLinesSaveRequest.Line item : sent) {
            StockCountLine line = own.get(item.lineId());
            line.record(item.countedQty(), keptDamaged(line, item), user.id(), now);
        }
    }

    /**
     * A missing damaged quantity keeps what the line already stored. The first save of an uncounted line stores 0.
     * Clearing the count (a null counted quantity) drops the damaged quantity, as {@link StockCountLine#record} does.
     */
    private static int keptDamaged(StockCountLine line, StockCountLinesSaveRequest.Line item) {
        if (item.countedQty() == null) {
            return 0;
        }
        if (item.damagedQty() != null) {
            return item.damagedQty();
        }
        return line == null ? 0 : line.getDamagedQty();
    }
    // endregion

    // region submit (owner: Y)
    @Override
    @Transactional
    public StockCountDetailResponse submit(AuthenticatedUser user, long id, StockCountSubmitRequest request) {
        StockCount count = access.lockCount(id);
        requireRecording(user, count, request == null ? null : request.expectedCountingRound());
        if (request != null && request.expectedLineIds() != null && !new HashSet<>(request.expectedLineIds()).equals(
                lines.findByStockCountIdOrderByProductIdAscExpiryDateAscIdAsc(id).stream()
                        .map(StockCountLine::getId).collect(Collectors.toSet()))) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG391");
        }
        recordLines(user, count, request == null ? null : request.lines());
        warehouseTasks.submitResult(user, TaskType.COUNTING, count.getId());
        notifications.notifyStoreManagers(count.getStoreId(), "STOCK_COUNT_SUBMITTED",
                String.format("Staff đã gửi kết quả kiểm kê phiếu kiểm kê #%d.", count.getId()), "STOCK_COUNT",
                count.getId());
        return mapper.toDetail(count, access.viewerOf(user, count));
    }
    // endregion

    // region confirm (owner: Z)
    @Override
    @Transactional
    public StockCountDetailResponse confirm(AuthenticatedUser user, long id, StockCountConfirmRequest request) {
        StockCount count = access.lockCount(id);
        access.requireManagerOf(user, count.getStoreId());
        requireResultSubmitted(count);
        requireCountDateReached(count);

        List<StockCountLine> all = lines.findByStockCountIdOrderByProductIdAscExpiryDateAscIdAsc(id);
        Set<Long> allIds = all.stream().map(StockCountLine::getId).collect(Collectors.toSet());
        Set<Long> removedIds = request.removedLineIds() == null ? Set.of() : new HashSet<>(request.removedLineIds());
        Map<Long, String> reasons = request.reasons() == null ? Map.of() : request.reasons().stream()
                .filter(r -> r.reason() != null && !r.reason().isBlank())
                .collect(Collectors.toMap(StockCountConfirmRequest.Reason::lineId, r -> r.reason().strip(), (a, b) -> b));

        // SC-7: only uncounted lines of this count may go, every other line is counted and a difference has a reason.
        // Opening stock has no book to differ from, so its lines need no reason (BR-86).
        boolean opening = count.getCountType() == CountType.OPENING;
        boolean invalid = !allIds.containsAll(removedIds) || removedIds.size() == all.size();
        List<StockCountLine> kept = all.stream().filter(l -> !removedIds.contains(l.getId())).toList();
        for (StockCountLine line : all) {
            if (removedIds.contains(line.getId())) {
                invalid |= line.isCounted();
            } else {
                boolean needsReason = !opening && line.isCounted()
                        && (line.difference() != 0 || line.damagedChange() != 0);
                invalid |= !line.isCounted() || (needsReason && !reasons.containsKey(line.getId()));
            }
        }
        if (invalid) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG236");
        }
        // SC-14: a count that already went to the Owner keeps its lines.
        if (!removedIds.isEmpty() && count.wasConfirmed()) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG243");
        }
        if (opening) {
            openingBalances.requireMonthOpen(count.getCountDate());
        } else {
            access.requireOpenPeriod(count.getInventoryPeriodId());
        }

        warehouseTasks.confirmResult(user, TaskType.COUNTING, id);
        List<StockCountLine> removed = all.stream().filter(l -> removedIds.contains(l.getId())).toList();
        if (!removed.isEmpty()) {
            lines.deleteAllInBatch(removed);
        }
        for (StockCountLine line : kept) {
            boolean needsReason = line.difference() != 0 || line.damagedChange() != 0;
            line.explain(needsReason ? reasons.get(line.getId()) : null);
            line.clearRecount();
        }
        boolean needsApproval = countSheets.needsApproval(kept);
        count.confirm(user.id(), needsApproval, LocalDateTime.now(clock));
        if (needsApproval) {
            notifications.notifyOwners("STOCK_COUNT_AWAITING_APPROVAL",
                    "Phiếu kiểm kê #%d có chênh lệch hoặc thay đổi hàng hỏng và đang chờ bạn duyệt.".formatted(id),
                    "STOCK_COUNT", id);
        } else {
            notifications.notifyOwners("STOCK_COUNT_COMPLETED",
                    "Phiếu kiểm kê #%d không có chênh lệch và đã hoàn tất.".formatted(id),
                    "STOCK_COUNT", id);
        }
        return mapper.toDetail(count, Viewer.MANAGER);
    }

    /** MSG247: a count dated in the future can be created as a plan, but not counted or confirmed before its date. */
    private void requireCountDateReached(StockCount count) {
        if (LocalDate.now(clock).isBefore(count.getCountDate())) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG247",
                    count.getCountDate().format(DateTimeFormatter.ofPattern("dd/MM/yyyy")));
        }
    }

    /** SC-6 (MSG235): the count is COUNTING, the counter sent the result and the book quantities are taken. */
    private void requireResultSubmitted(StockCount count) {
        boolean submitted = tasks.findOpenForUpdate(TaskType.COUNTING, count.getId())
                .map(WarehouseTask::getStatus).filter(s -> s == WarehouseTaskStatus.RESULT_SUBMITTED).isPresent();
        if (count.getStatus() != StockCountStatus.COUNTING || !submitted || count.needsBookQuantities()) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG235");
        }
    }
    // endregion

    // region requestRecount (owner: Z)
    @Override
    @Transactional
    public StockCountDetailResponse requestRecount(AuthenticatedUser user, long id, StockCountRecountRequest request) {
        StockCount count = access.lockCount(id);
        boolean byOwner = !access.isManagerOf(user, count.getStoreId());
        if (byOwner) {
            access.requireOwner(user);
            if (count.getStatus() != StockCountStatus.AWAITING_APPROVAL) {
                throw new BusinessException(HttpStatus.CONFLICT, "MSG235");
            }
        } else {
            requireResultSubmitted(count);
        }

        Set<Long> lineIds = new HashSet<>(request.lineIds());
        List<StockCountLine> chosen = lines.findByStockCountIdOrderByProductIdAscExpiryDateAscIdAsc(id).stream()
                .filter(l -> lineIds.contains(l.getId())).toList();
        if (chosen.size() != lineIds.size()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG237");
        }

        String reason = request.reason().strip();
        chosen.forEach(l -> l.requestRecount(reason));
        count.returnForRecount();
        long counter = warehouseTasks.returnForRecount(TaskType.COUNTING, id);
        notifications.notify(counter, "STOCK_COUNT_RECOUNT",
                "Phiếu kiểm kê #%d có %d dòng cần đếm lại.".formatted(id, chosen.size()), "STOCK_COUNT", id);
        if (byOwner) {
            notifications.notifyStoreManagers(count.getStoreId(), "STOCK_COUNT_RECOUNT",
                    "Owner trả %d dòng của phiếu kiểm kê #%d về đếm lại.".formatted(chosen.size(), id), "STOCK_COUNT", id);
        }
        return mapper.toDetail(count, byOwner ? Viewer.OWNER : Viewer.MANAGER);
    }
    // endregion

    // region approve (owner: Z)
    @Override
    @Transactional
    public StockCountDetailResponse approve(AuthenticatedUser user, long id, StockCountApproveRequest request) {
        StockCount count = access.lockCount(id);
        access.requireOwner(user);
        if (count.getStatus() != StockCountStatus.AWAITING_APPROVAL) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG235");
        }
        if (count.getCountType() == CountType.OPENING) {
            // UC-96: the counted stock becomes opening lots at the initial unit costs (BR-74, BR-86).
            openingBalances.post(count, user.id());
            return finishApproval(user, count, request);
        }
        access.requireOpenPeriod(count.getInventoryPeriodId());

        List<CountPosting> steps = planCountAdjustments(count);
        // BR-83: the differences belong to the period and the end of the count day, even if approved a month later.
        LocalDateTime occurredAt = count.getCountDate().atTime(23, 59, 59);
        Map<Long, Product> surplusParts = products.findAllById(steps.stream().filter(step -> step.lotId() == null)
                .map(CountPosting::productId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Product::getId, Function.identity()));
        // Runs of one kind (a lot adjustment, or a surplus with no lot) are posted together, each in step order, so
        // every part sees its postings in the order this loop always used. The surplus price is read when its run is
        // built; a surplus never moves the average, so it is the same price the one-by-one loop read.
        int start = 0;
        while (start < steps.size()) {
            boolean withLot = steps.get(start).lotId() != null;
            int end = start;
            while (end < steps.size() && (steps.get(end).lotId() != null) == withLot) {
                end++;
            }
            List<CountPosting> run = steps.subList(start, end);
            if (withLot) {
                posting.adjustLotsAll(run.stream().map(step -> new LotAdjustPosting(count.getStoreId(), step.lotId(),
                        step.status(), step.quantity(), MovementType.COUNT_ADJUSTMENT, SourceRef.stockCount(id),
                        user.id(), step.reason(), count.getInventoryPeriodId(), occurredAt)).toList());
            } else {
                posting.receiveNewLotsAll(run.stream().map(step -> {
                    // Surplus with no lot: a new lot at the moving average, so the average does not move (BR-74, BR-81).
                    Product part = surplusParts.get(step.productId());
                    BigDecimal average = part == null ? null : part.getMovingAvgCost();
                    long price = average == null ? 0 : average.setScale(0, RoundingMode.HALF_UP).longValueExact();
                    return new NewLotPosting(count.getStoreId(), step.productId(), LotSourceType.COUNT_SURPLUS, null,
                            null, count.getCountDate(), price, null, null, null, step.quantities(),
                            MovementType.COUNT_ADJUSTMENT, SourceRef.stockCount(id), user.id(), step.reason(),
                            count.getInventoryPeriodId(), occurredAt);
                }).toList());
            }
            start = end;
        }

        return finishApproval(user, count, request);
    }

    private StockCountDetailResponse finishApproval(AuthenticatedUser user, StockCount count,
                                                    StockCountApproveRequest request) {
        String decision = request == null || request.decisionReason() == null || request.decisionReason().isBlank()
                ? null : request.decisionReason().strip();
        count.approve(user.id(), decision, LocalDateTime.now(clock));
        String message = count.getCountType() == CountType.OPENING
                ? "Owner đã duyệt tồn đầu kỳ của phiếu kiểm kê #%d." : "Owner đã duyệt chênh lệch của phiếu kiểm kê #%d.";
        notifications.notifyStoreManagers(count.getStoreId(), "STOCK_COUNT_APPROVED",
                message.formatted(count.getId()), "STOCK_COUNT", count.getId());
        return mapper.toDetail(count, Viewer.OWNER);
    }

    /**
     * One posting of an approval. A null lot is a new surplus lot; {@code quantities} is set only then.
     * Write-offs are posted before a same-lot move between AVAILABLE and DAMAGED, so the move is visible on its own.
     */
    private record CountPosting(long productId, Long lotId, StockStatus status, int quantity,
                                Map<StockStatus, Integer> quantities, String reason) {

        static CountPosting adjust(long productId, long lotId, StockStatus status, int quantity, String reason) {
            return new CountPosting(productId, lotId, status, quantity, null, reason);
        }

        static CountPosting surplus(long productId, Map<StockStatus, Integer> quantities, String reason) {
            return new CountPosting(productId, null, null, 0, quantities, reason);
        }
    }

    private static final class LotStock {
        private int available;
        private int damaged;

        private LotStock(int available, int damaged) {
            this.available = available;
            this.damaged = damaged;
        }
    }

    /**
     * A04: sellable change and damaged change are posted separately. A drop in damaged goods is a write-off of DAMAGED,
     * not a deduction from AVAILABLE. Where the two changes are opposite, the shared amount moves on the same lot.
     * A line with no lot uses the lots without expiry, oldest received first; a surplus with no lot is a new lot.
     */
    private List<CountPosting> planCountAdjustments(StockCount count) {
        List<StockCountLine> changed = lines.findByStockCountIdOrderByProductIdAscExpiryDateAscIdAsc(count.getId())
                .stream().filter(l -> l.isCounted() && (l.difference() != 0 || l.damagedChange() != 0))
                .sorted(Comparator.comparing(StockCountLine::getProductId)).toList();
        if (changed.isEmpty()) {
            return List.of();
        }
        List<Long> productIds = changed.stream().map(StockCountLine::getProductId).distinct().toList();
        Map<Long, String> skus = products.findAllById(productIds).stream()
                .collect(Collectors.toMap(Product::getId, Product::getSku));
        Map<Long, LotStock> held = new HashMap<>();
        Map<Long, List<CountedLot>> withoutExpiry = new HashMap<>();
        for (CountedLot lot : lotBalances.findCountedLots(count.getStoreId(), productIds)) {
            held.put(lot.getLotId(), new LotStock(lot.getAvailable(), lot.getDamaged()));
            if (lot.getExpiryDate() == null) {
                withoutExpiry.computeIfAbsent(lot.getProductId(), k -> new ArrayList<>()).add(lot);
            }
        }

        List<CountPosting> steps = new ArrayList<>();
        for (StockCountLine line : changed) {
            int goodChange = (line.getCountedQty() - line.getDamagedQty())
                    - (line.getBookQty() - line.getBookDamagedQty());
            int damagedChange = line.damagedChange();
            if (line.getLotId() != null) {
                applyOnLot(held, line.getLotId(), goodChange, damagedChange, steps, line.getProductId(),
                        skus.get(line.getProductId()), line.getLotId(), line.getReason());
            } else {
                applyAcrossLots(held, withoutExpiry.getOrDefault(line.getProductId(), List.of()), goodChange,
                        damagedChange, steps, line.getProductId(), skus.get(line.getProductId()), line.getReason());
            }
        }
        return steps;
    }

    /** Both changes of one counted lot, checked against that lot before anything is emitted. */
    private static void applyOnLot(Map<Long, LotStock> held, long lotId, int goodChange, int damagedChange,
                                   List<CountPosting> steps, long product, String sku, Object lotLabel, String reason) {
        Split split = Split.of(goodChange, damagedChange);
        LotStock stock = held.computeIfAbsent(lotId, id -> new LotStock(0, 0));
        if (stock.available < split.availableTaken()) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG241", sku, lotLabel);
        }
        if (stock.damaged < split.damagedTaken()) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG267", sku, lotLabel);
        }
        if (split.availableWriteOff() > 0) {
            stock.available -= split.availableWriteOff();
            steps.add(CountPosting.adjust(product, lotId, StockStatus.AVAILABLE, -split.availableWriteOff(), reason));
        }
        if (split.damagedWriteOff() > 0) {
            stock.damaged -= split.damagedWriteOff();
            steps.add(CountPosting.adjust(product, lotId, StockStatus.DAMAGED, -split.damagedWriteOff(), reason));
        }
        moveOnLot(stock, steps, product, lotId, split, reason);
        if (split.availableSurplus() > 0) {
            stock.available += split.availableSurplus();
            steps.add(CountPosting.adjust(product, lotId, StockStatus.AVAILABLE, split.availableSurplus(), reason));
        }
        if (split.damagedSurplus() > 0) {
            stock.damaged += split.damagedSurplus();
            steps.add(CountPosting.adjust(product, lotId, StockStatus.DAMAGED, split.damagedSurplus(), reason));
        }
    }

    /** The same split for the lots without expiry. A leftover surplus becomes one new lot. */
    private static void applyAcrossLots(Map<Long, LotStock> held, List<CountedLot> lots, int goodChange,
                                        int damagedChange, List<CountPosting> steps, long product, String sku,
                                        String reason) {
        Split split = Split.of(goodChange, damagedChange);
        take(held, lots, StockStatus.AVAILABLE, split.availableWriteOff(), steps, product, sku, reason);
        take(held, lots, StockStatus.DAMAGED, split.damagedWriteOff(), steps, product, sku, reason);
        moveAcross(held, lots, split.toDamaged(), StockStatus.AVAILABLE, StockStatus.DAMAGED, steps, product, sku,
                reason);
        moveAcross(held, lots, split.toAvailable(), StockStatus.DAMAGED, StockStatus.AVAILABLE, steps, product, sku,
                reason);
        Map<StockStatus, Integer> surplus = new LinkedHashMap<>();
        if (split.availableSurplus() > 0) {
            surplus.put(StockStatus.AVAILABLE, split.availableSurplus());
        }
        if (split.damagedSurplus() > 0) {
            surplus.put(StockStatus.DAMAGED, split.damagedSurplus());
        }
        if (!surplus.isEmpty()) {
            steps.add(CountPosting.surplus(product, surplus, reason));
        }
    }

    private static void take(Map<Long, LotStock> held, List<CountedLot> lots, StockStatus status, int quantity,
                             List<CountPosting> steps, long product, String sku, String reason) {
        int left = quantity;
        for (CountedLot lot : lots) {
            if (left == 0) {
                break;
            }
            LotStock stock = held.get(lot.getLotId());
            if (stock == null) {
                continue;
            }
            int have = status == StockStatus.AVAILABLE ? stock.available : stock.damaged;
            int take = Math.min(left, have);
            if (take == 0) {
                continue;
            }
            if (status == StockStatus.AVAILABLE) {
                stock.available -= take;
            } else {
                stock.damaged -= take;
            }
            steps.add(CountPosting.adjust(product, lot.getLotId(), status, -take, reason));
            left -= take;
        }
        if (left > 0) {
            throw new BusinessException(HttpStatus.CONFLICT, status == StockStatus.AVAILABLE ? "MSG241" : "MSG267",
                    sku, "không lô");
        }
    }

    private static void moveAcross(Map<Long, LotStock> held, List<CountedLot> lots, int quantity, StockStatus from,
                                   StockStatus to, List<CountPosting> steps, long product, String sku, String reason) {
        int left = quantity;
        for (CountedLot lot : lots) {
            if (left == 0) {
                break;
            }
            LotStock stock = held.get(lot.getLotId());
            if (stock == null) {
                continue;
            }
            int have = from == StockStatus.AVAILABLE ? stock.available : stock.damaged;
            int take = Math.min(left, have);
            if (take == 0) {
                continue;
            }
            if (from == StockStatus.AVAILABLE) {
                stock.available -= take;
                stock.damaged += take;
            } else {
                stock.damaged -= take;
                stock.available += take;
            }
            steps.add(CountPosting.adjust(product, lot.getLotId(), from, -take, reason));
            steps.add(CountPosting.adjust(product, lot.getLotId(), to, take, reason));
            left -= take;
        }
        if (left > 0) {
            throw new BusinessException(HttpStatus.CONFLICT, from == StockStatus.AVAILABLE ? "MSG241" : "MSG267",
                    sku, "không lô");
        }
    }

    private static void moveOnLot(LotStock stock, List<CountPosting> steps, long product, long lotId, Split split,
                                  String reason) {
        if (split.toDamaged() > 0) {
            stock.available -= split.toDamaged();
            stock.damaged += split.toDamaged();
            steps.add(CountPosting.adjust(product, lotId, StockStatus.AVAILABLE, -split.toDamaged(), reason));
            steps.add(CountPosting.adjust(product, lotId, StockStatus.DAMAGED, split.toDamaged(), reason));
        }
        if (split.toAvailable() > 0) {
            stock.damaged -= split.toAvailable();
            stock.available += split.toAvailable();
            steps.add(CountPosting.adjust(product, lotId, StockStatus.DAMAGED, -split.toAvailable(), reason));
            steps.add(CountPosting.adjust(product, lotId, StockStatus.AVAILABLE, split.toAvailable(), reason));
        }
    }

    /**
     * Splits the two signed changes into a same-lot move and whatever is left to write off or add.
     * {@code toDamaged} moves AVAILABLE to DAMAGED; {@code toAvailable} moves the other way.
     */
    private record Split(int availableWriteOff, int damagedWriteOff, int toDamaged, int toAvailable,
                         int availableSurplus, int damagedSurplus) {

        static Split of(int goodChange, int damagedChange) {
            int toAvailable = Math.min(Math.max(goodChange, 0), Math.max(-damagedChange, 0));
            int toDamaged = Math.min(Math.max(-goodChange, 0), Math.max(damagedChange, 0));
            return new Split(Math.max(-goodChange, 0) - toDamaged, Math.max(-damagedChange, 0) - toAvailable,
                    toDamaged, toAvailable, Math.max(goodChange, 0) - toAvailable,
                    Math.max(damagedChange, 0) - toDamaged);
        }

        int availableTaken() {
            return availableWriteOff + toDamaged;
        }

        int damagedTaken() {
            return damagedWriteOff + toAvailable;
        }
    }
    // endregion
}
