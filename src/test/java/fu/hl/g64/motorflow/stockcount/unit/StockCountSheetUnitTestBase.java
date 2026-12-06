package fu.hl.g64.motorflow.stockcount.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.catalog.entity.PartCategory;
import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.entity.enums.PartCategoryStatus;
import fu.hl.g64.motorflow.catalog.entity.enums.ProductStatus;
import fu.hl.g64.motorflow.catalog.entity.enums.VehicleType;
import fu.hl.g64.motorflow.catalog.repository.PartCategoryRepository;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.inventory.entity.InventoryPeriod;
import fu.hl.g64.motorflow.inventory.entity.StockCount;
import fu.hl.g64.motorflow.inventory.entity.StockCountLine;
import fu.hl.g64.motorflow.inventory.entity.StockCountRequest;
import fu.hl.g64.motorflow.inventory.entity.StockCountRequestProduct;
import fu.hl.g64.motorflow.inventory.entity.enums.InventoryPeriodStatus;
import fu.hl.g64.motorflow.inventory.entity.enums.ScopeType;
import fu.hl.g64.motorflow.inventory.helper.InventoryPeriods;
import fu.hl.g64.motorflow.inventory.repository.InventoryPeriodRepository;
import fu.hl.g64.motorflow.inventory.repository.LotBalanceRepository;
import fu.hl.g64.motorflow.inventory.repository.LotRepository;
import fu.hl.g64.motorflow.inventory.repository.StockBalanceRepository;
import fu.hl.g64.motorflow.inventory.repository.StockCountLineRepository;
import fu.hl.g64.motorflow.inventory.repository.StockCountRepository;
import fu.hl.g64.motorflow.inventory.repository.StockCountRequestProductRepository;
import fu.hl.g64.motorflow.inventory.repository.StockCountRequestRepository;
import fu.hl.g64.motorflow.inventory.repository.StockMovementRepository;
import fu.hl.g64.motorflow.inventory.service.InventoryPostingService;
import fu.hl.g64.motorflow.operation.repository.WarehouseTaskRepository;
import fu.hl.g64.motorflow.operation.service.NotificationService;
import fu.hl.g64.motorflow.operation.service.WarehouseTaskService;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.stockcount.dto.StockCountDetailResponse;
import fu.hl.g64.motorflow.stockcount.helper.OpeningBalances;
import fu.hl.g64.motorflow.stockcount.helper.StockCountAccess;
import fu.hl.g64.motorflow.stockcount.helper.StockCountMapper;
import fu.hl.g64.motorflow.stockcount.service.CountSheetService;
import fu.hl.g64.motorflow.stockcount.service.impl.StockCountServiceImpl;
import fu.hl.g64.motorflow.store.entity.enums.StoreStatus;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.CLOCK;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.product;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.store;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Report 5.1 sheet base for StockCountServiceImpl (clock 2026-11-27 10:00).
 * Store 2 ("Kệ A"), 3, 4 ACTIVE; periods 11/2026 OPEN, 10/2026 CLOSED; parts P1=1, P2=2; categories 1, 3 ACTIVE,
 * 2 INACTIVE.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
abstract class StockCountSheetUnitTestBase {

    static final long P1 = 1L, P2 = 2L;
    static final LocalDate NOVEMBER = LocalDate.of(2026, 11, 1);
    static final LocalDate OCTOBER = LocalDate.of(2026, 10, 1);

    @Mock StockCountRepository counts;
    @Mock StockCountLineRepository lines;
    @Mock StockCountRequestRepository requests;
    @Mock StockCountRequestProductRepository requestProducts;
    @Mock LotBalanceRepository lotBalances;
    @Mock StockBalanceRepository stockBalances;
    @Mock ProductRepository products;
    @Mock PartCategoryRepository categories;
    @Mock StoreRepository stores;
    @Mock WarehouseTaskRepository tasks;
    @Mock InventoryPeriodRepository periods;
    @Mock InventoryPostingService posting;
    @Mock StockMovementRepository movements;
    @Mock LotRepository lots;
    @Mock WarehouseTaskService warehouseTasks;
    @Mock NotificationService notifications;
    @Mock CountSheetService countSheets;
    @Mock StockCountMapper mapper;

    StockCountServiceImpl service;
    final StockCountDetailResponse detail = mock(StockCountDetailResponse.class);

    final AuthenticatedUser owner = auth(1L, Role.OWNER, null);
    final AuthenticatedUser bmCg = auth(21L, Role.BRANCH_MANAGER, 2L);
    final AuthenticatedUser bmHd = auth(31L, Role.BRANCH_MANAGER, 3L);
    final AuthenticatedUser bmStore4 = auth(41L, Role.BRANCH_MANAGER, 4L);
    final AuthenticatedUser nvCg1 = auth(22L, Role.STAFF, 2L);
    final AuthenticatedUser nvCg2 = auth(23L, Role.STAFF, 2L);

    final Map<Long, InventoryPeriodStatus> periodStatus = new HashMap<>();
    final Map<Long, Product> parts = new HashMap<>();
    final Map<Long, StockCount> countMap = new HashMap<>();
    final Map<Long, List<StockCountLine>> linesByCount = new HashMap<>();

    @BeforeEach
    void baseData() {
        InventoryPeriods inventoryPeriods = new InventoryPeriods(periods);
        StockCountAccess access = new StockCountAccess(counts, requests, tasks, periods);
        OpeningBalances openingBalances = new OpeningBalances(movements, periods, inventoryPeriods, lines, products,
                lots, posting);
        service = new StockCountServiceImpl(counts, lines, requests, requestProducts, lotBalances, stockBalances,
                products, categories, stores, tasks, inventoryPeriods, posting, openingBalances, warehouseTasks,
                notifications, countSheets, access, mapper, CLOCK);

        periodStatus.clear();
        periodStatus.put(11L, InventoryPeriodStatus.OPEN);
        periodStatus.put(10L, InventoryPeriodStatus.CLOSED);
        InventoryPeriod november = period(11L);
        InventoryPeriod october = period(10L);
        when(periods.findByPeriodMonth(any())).thenReturn(Optional.empty());
        when(periods.findByPeriodMonth(NOVEMBER)).thenReturn(Optional.of(november));
        when(periods.findByPeriodMonth(OCTOBER)).thenReturn(Optional.of(october));
        when(periods.findForPostingByPeriodMonth(any())).thenReturn(Optional.empty());
        when(periods.findForPostingByPeriodMonth(NOVEMBER)).thenReturn(Optional.of(november));
        when(periods.findForPostingByPeriodMonth(OCTOBER)).thenReturn(Optional.of(october));
        when(periods.findById(anyLong())).thenReturn(Optional.empty());
        when(periods.findById(11L)).thenReturn(Optional.of(november));
        when(periods.findById(10L)).thenReturn(Optional.of(october));
        when(periods.existsByStatusAndPeriodMonthGreaterThanEqual(any(), any())).thenAnswer(inv -> {
            InventoryPeriodStatus wanted = inv.getArgument(0);
            LocalDate from = inv.getArgument(1);
            return wanted == InventoryPeriodStatus.CLOSED
                    && ((periodStatus.get(11L) == InventoryPeriodStatus.CLOSED && !NOVEMBER.isBefore(from))
                            || (periodStatus.get(10L) == InventoryPeriodStatus.CLOSED && !OCTOBER.isBefore(from)));
        });

        when(stores.findById(anyLong())).thenReturn(Optional.empty());
        when(stores.findById(2L)).thenReturn(Optional.of(store(2L, StoreStatus.ACTIVE, false)));
        when(stores.findById(3L)).thenReturn(Optional.of(store(3L, StoreStatus.ACTIVE, false)));
        when(stores.findById(4L)).thenReturn(Optional.of(store(4L, StoreStatus.ACTIVE, false)));
        when(stores.findForUpdateById(anyLong())).thenReturn(Optional.empty());
        when(stores.findForUpdateById(2L)).thenReturn(Optional.of(store(2L, StoreStatus.ACTIVE, false)));
        when(stores.findForUpdateById(4L)).thenReturn(Optional.of(store(4L, StoreStatus.ACTIVE, false)));
        when(stockBalances.findStorageAreas(2L)).thenReturn(List.of("Kệ A"));

        parts.clear();
        parts.put(P1, product(P1, "P1", ProductStatus.ACTIVE));
        parts.put(P2, product(P2, "P2", ProductStatus.ACTIVE));
        when(products.findAllById(any())).thenAnswer(inv -> {
            Collection<Long> ids = inv.getArgument(0);
            return ids.stream().distinct().filter(parts::containsKey).map(parts::get).toList();
        });

        when(categories.findById(anyLong())).thenReturn(Optional.empty());
        when(categories.findById(1L)).thenReturn(Optional.of(category(1L, PartCategoryStatus.ACTIVE)));
        when(categories.findById(2L)).thenReturn(Optional.of(category(2L, PartCategoryStatus.INACTIVE)));
        when(categories.findById(3L)).thenReturn(Optional.of(category(3L, PartCategoryStatus.ACTIVE)));

        countMap.clear();
        linesByCount.clear();
        when(counts.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(countMap.get(inv.<Long>getArgument(0))));
        when(counts.findForUpdate(anyLong())).thenAnswer(inv -> Optional.ofNullable(countMap.get(inv.<Long>getArgument(0))));
        when(requests.findById(anyLong())).thenReturn(Optional.empty());
        when(requests.findForUpdate(anyLong())).thenReturn(Optional.empty());
        when(lines.findByStockCountIdOrderByProductIdAscExpiryDateAscIdAsc(anyLong()))
                .thenAnswer(inv -> linesByCount.getOrDefault(inv.<Long>getArgument(0), List.of()));
        when(lots.findProductIdsWithSourceType(any(), any())).thenReturn(java.util.Set.of());
        when(countSheets.needsApproval(any())).thenAnswer(inv -> {
            List<StockCountLine> kept = inv.getArgument(0);
            return kept.stream().anyMatch(StockCountLine::needsApproval);
        });
        when(mapper.toDetail(any(), any())).thenReturn(detail);
    }

    private InventoryPeriod period(long id) {
        InventoryPeriod period = mock(InventoryPeriod.class);
        when(period.getId()).thenReturn(id);
        when(period.isOpen()).thenAnswer(inv -> periodStatus.get(id) == InventoryPeriodStatus.OPEN);
        when(period.getPeriodMonth()).thenReturn(id == 11L ? NOVEMBER : OCTOBER);
        return period;
    }

    private static PartCategory category(long id, PartCategoryStatus status) {
        PartCategory category = withId(PartCategory.create("Nhóm " + id, VehicleType.MOTORCYCLE, null, null, NOW), id);
        return with(category, "status", status);
    }

    StockCountRequest countRequest(long id, long storeId, ScopeType scope, List<Long> productIds) {
        StockCountRequest request = withId(StockCountRequest.create(storeId, scope, null, null, "Kiểm cuối quý", 1L,
                NOW), id);
        when(requests.findById(id)).thenReturn(Optional.of(request));
        when(requests.findForUpdate(id)).thenReturn(Optional.of(request));
        when(requestProducts.findByStockCountRequestIdOrderByProductId(id)).thenReturn(productIds.stream()
                .map(productId -> StockCountRequestProduct.create(id, productId)).toList());
        return request;
    }

    StockCount registerCount(long id, StockCount count) {
        withId(count, id);
        countMap.put(id, count);
        return count;
    }

    StockCountLine line(long id, long countId, long productId, Long lotId, LocalDate expiry, int book,
                        int bookDamaged) {
        StockCountLine line = withId(StockCountLine.create(countId, productId, lotId, expiry), id);
        line.takeBookQty(book, bookDamaged);
        linesByCount.computeIfAbsent(countId, k -> new ArrayList<>()).add(line);
        return line;
    }

    static LotBalanceRepository.CountedLot countedLot(long productId, long lotId, LocalDate expiry, int available,
                                                      int damaged) {
        return new LotBalanceRepository.CountedLot() {
            @Override public Long getProductId() { return productId; }
            @Override public Long getLotId() { return lotId; }
            @Override public LocalDate getExpiryDate() { return expiry; }
            @Override public int getAvailable() { return available; }
            @Override public int getDamaged() { return damaged; }
        };
    }
}
