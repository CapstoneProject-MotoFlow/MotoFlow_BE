package fu.hl.g64.motorflow.report.service.impl;

import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.repository.PartCategoryRepository;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.common.config.HouseholdProperties;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.inventory.dto.StockSource;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.report.dto.EInvoiceReport;
import fu.hl.g64.motorflow.report.dto.EstimatedTaxReport;
import fu.hl.g64.motorflow.report.dto.GrossMarginReport;
import fu.hl.g64.motorflow.report.dto.MarginGrouping;
import fu.hl.g64.motorflow.report.dto.ReportGrouping;
import fu.hl.g64.motorflow.report.dto.SalesCollectionReport;
import fu.hl.g64.motorflow.report.dto.SalesCollectionReport.Figures;
import fu.hl.g64.motorflow.report.dto.SalesCollectionReport.PeriodRow;
import fu.hl.g64.motorflow.report.dto.SalesCollectionReport.StoreRow;
import fu.hl.g64.motorflow.report.helper.AccountingWorkbook;
import fu.hl.g64.motorflow.report.helper.HkdTaxEstimator;
import fu.hl.g64.motorflow.report.helper.HkdTaxEstimator.TaxDay;
import fu.hl.g64.motorflow.report.helper.ReportScope;
import fu.hl.g64.motorflow.report.repository.ReportQueries;
import fu.hl.g64.motorflow.report.service.ReportService;
import fu.hl.g64.motorflow.sales.entity.enums.EInvoiceBuyerType;
import fu.hl.g64.motorflow.sales.helper.OrderEInvoices;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.Store;
import fu.hl.g64.motorflow.store.entity.enums.StoreStatus;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import fu.hl.g64.motorflow.tax.helper.HouseholdTaxRules;
import fu.hl.g64.motorflow.tax.helper.TaxRules;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Year;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import static fu.hl.g64.motorflow.report.repository.ReportQueries.number;

@Service
@RequiredArgsConstructor
public class ReportServiceImpl implements ReportService {

    private final ReportQueries queries;
    private final StoreRepository stores;
    private final ProductRepository products;
    private final PartCategoryRepository categories;
    private final AccountingWorkbook workbook;
    private final TaxRules taxRules;
    private final HouseholdProperties household;
    private final Clock clock;

    @Transactional(readOnly = true)
    @Override
    public SalesCollectionReport salesCollection(AuthenticatedUser user, Long storeId, LocalDate from, LocalDate to,
                                                 ReportGrouping groupBy) {
        ReportScope scope = ReportScope.of(user, storeId, from, to, LocalDate.now(clock), stores);
        ReportGrouping grouping = groupBy == null ? ReportGrouping.DAY : groupBy;
        String unit = grouping == ReportGrouping.MONTH ? "month" : "day";

        // (store, day) -> [orders, revenue, credit sales, order payments, refunds, debt, revenue corr., coll. corr.,
        // receivable corr., deposits received, deposits refunded, deposits applied, deposits forfeited,
        // cash collected, transfer collected]
        Map<Long, Map<LocalDate, long[]>> cells = new HashMap<>();
        queries.sales(scope.storeId(), scope.start(), scope.end(), unit).forEach(r -> {
            long[] c = cell(cells, r);
            c[0] += number(r.get("orders"));
            c[1] += number(r.get("revenue"));
            c[2] += number(r.get("credit_sales"));
        });
        queries.orderCollections(scope.storeId(), scope.start(), scope.end(), unit).forEach(r -> {
            long[] c = cell(cells, r);
            c[3] += number(r.get("order_payments"));
            c[4] += number(r.get("refunds"));
            c[9] += number(r.get("deposits_received"));
            c[10] += number(r.get("deposits_refunded"));
            c[13] += number(r.get("cash_collected"));
            c[14] += number(r.get("transfer_collected"));
        });
        queries.depositMovements(scope.storeId(), scope.start(), scope.end(), unit).forEach(r -> {
            long[] c = cell(cells, r);
            c[11] += number(r.get("deposits_applied"));
            c[12] += number(r.get("deposits_forfeited"));
        });
        queries.debtCollections(scope.storeId(), scope.start(), scope.end(), unit).forEach(r -> {
            long[] c = cell(cells, r);
            c[5] += number(r.get("debt_collected"));
            c[13] += number(r.get("debt_cash"));
            c[14] += number(r.get("debt_transfer"));
        });
        queries.amountCorrections(scope.storeId(), scope.start(), scope.end(), unit).forEach(r -> {
            long[] c = cell(cells, r);
            c[6] += number(r.get("revenue_corrections"));
            c[7] += number(r.get("collection_corrections"));
            c[8] += number(r.get("receivable_corrections"));
        });
        Map<Long, Long> owed = queries.receivableAt(scope.storeId(), scope.end()).stream()
                .collect(Collectors.toMap(r -> number(r.get("store_id")), r -> number(r.get("remaining"))));

        Set<Long> storeIds = new HashSet<>(cells.keySet());
        storeIds.addAll(owed.keySet());
        if (scope.storeId() != null) {
            storeIds.add(scope.storeId());
        } else {
            stores.findByStatusOrderByStoreNameAsc(StoreStatus.ACTIVE).forEach(s -> storeIds.add(s.getId()));
        }
        List<StoreRow> storeRows = stores.findAllById(storeIds).stream()
                .sorted(Comparator.comparing(Store::getStoreName).thenComparing(Store::getId))
                .map(store -> {
                    Figures f = cells.getOrDefault(store.getId(), Map.of()).values().stream().map(c -> figures(c, null))
                            .reduce(Figures.ZERO, Figures::plus);
                    return new StoreRow(store.getId(), store.getStoreName(), withOwed(f,
                            owed.getOrDefault(store.getId(), 0L)));
                })
                .toList();

        Map<LocalDate, Figures> byPeriod = new TreeMap<>();
        cells.values().forEach(days -> days.forEach((day, c) ->
                byPeriod.merge(day, figures(c, null), Figures::plus)));
        List<PeriodRow> periods = new ArrayList<>();
        LocalDate day = grouping == ReportGrouping.MONTH ? scope.first().withDayOfMonth(1) : scope.first();
        while (!day.isAfter(scope.last())) {
            LocalDate next = grouping == ReportGrouping.MONTH ? day.plusMonths(1) : day.plusDays(1);
            LocalDate first = day.isBefore(scope.first()) ? scope.first() : day;
            LocalDate last = next.minusDays(1).isAfter(scope.last()) ? scope.last() : next.minusDays(1);
            periods.add(new PeriodRow(first, last, byPeriod.getOrDefault(day, Figures.ZERO)));
            day = next;
        }
        Figures total = storeRows.stream().map(StoreRow::figures).reduce(Figures.ZERO, Figures::plus);
        return new SalesCollectionReport(scope.first(), scope.last(), grouping, scope.storeId(),
                total.receivableAtEnd() == null ? withOwed(total, 0) : total, periods, storeRows);
    }

    @Transactional(readOnly = true)
    @Override
    public GrossMarginReport grossMargin(AuthenticatedUser user, Long storeId, Long categoryId, Long productId,
                                         LocalDate from, LocalDate to, MarginGrouping groupBy) {
        ReportScope scope = ReportScope.of(user, storeId, from, to, LocalDate.now(clock), stores);
        MarginGrouping grouping = groupBy == null ? MarginGrouping.STORE : groupBy;
        if (categoryId != null && !categories.existsById(categoryId)) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "MSG61");
        }
        if (productId != null && !products.existsById(productId)) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "MSG57");
        }
        List<Map<String, Object>> rows = queries.margins(scope.storeId(), categoryId, productId, scope.start(),
                scope.end());
        Map<Long, Product> parts = products.findAllById(rows.stream().map(r -> number(r.get("product_id")))
                .collect(Collectors.toSet())).stream().collect(Collectors.toMap(Product::getId, Function.identity()));

        // key id -> [quantity, revenue, cost, correction revenue, correction cost, write-off]
        Map<Long, long[]> sums = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            Product part = parts.get(number(r.get("product_id")));
            long key = switch (grouping) {
                case STORE -> number(r.get("store_id"));
                case CATEGORY -> part.getCategoryId();
                case PRODUCT -> part.getId();
            };
            long[] s = sums.computeIfAbsent(key, k -> new long[6]);
            s[0] += number(r.get("quantity"));
            s[1] += number(r.get("revenue"));
            s[2] += number(r.get("cost"));
            s[3] += number(r.get("correction_revenue"));
            s[4] += number(r.get("correction_cost"));
            s[5] += number(r.get("write_off_value"));
        }
        if (grouping == MarginGrouping.STORE && scope.storeId() != null) {
            sums.computeIfAbsent(scope.storeId(), k -> new long[6]);
        }

        List<GrossMarginReport.Row> result = new ArrayList<>();
        switch (grouping) {
            case STORE -> stores.findAllById(sums.keySet()).forEach(s -> result.add(new GrossMarginReport.Row(
                    s.getId(), null, s.getStoreName(), margin(sums.get(s.getId())))));
            case CATEGORY -> categories.findAllById(sums.keySet()).forEach(c -> result.add(new GrossMarginReport.Row(
                    c.getId(), null, c.getCategoryName(), margin(sums.get(c.getId())))));
            case PRODUCT -> sums.keySet().forEach(id -> result.add(new GrossMarginReport.Row(id,
                    parts.get(id).getSku(), parts.get(id).getPartName(), margin(sums.get(id)))));
        }
        result.sort(Comparator.comparing((GrossMarginReport.Row r) -> r.figures().revenue()).reversed()
                .thenComparing(GrossMarginReport.Row::name).thenComparing(GrossMarginReport.Row::id));
        long[] all = new long[6];
        sums.values().forEach(s -> {
            for (int i = 0; i < all.length; i++) {
                all[i] += s[i];
            }
        });
        return new GrossMarginReport(scope.first(), scope.last(), grouping, scope.storeId(), categoryId, productId,
                margin(all), result);
    }

    @Transactional(readOnly = true)
    @Override
    public ExportedFile accountingExport(AuthenticatedUser user, Long storeId, LocalDate from, LocalDate to) {
        ReportScope scope = ReportScope.of(user, storeId, from, to, LocalDate.now(clock), stores);
        SalesCollectionReport daily = salesCollection(user, scope.storeId(), scope.first(), scope.last(),
                ReportGrouping.DAY);
        Map<Long, String> storeNames = stores.findAll().stream()
                .collect(Collectors.toMap(Store::getId, Store::getStoreName));
        Long scoped = scope.storeId();
        // HKD item 6a: the stock sheets read the movement types of the UC-88 sources, so their quantities agree.
        byte[] content = workbook.write(scope, new AccountingWorkbook.Data(daily,
                queries.salesDocuments(scoped, scope.start(), scope.end()),
                queries.purchaseDocuments(scoped, scope.start(), scope.end()),
                queries.stockLines(scoped, scope.start(), scope.end(), names(StockSource.PURCHASE_RECEIPT.types())),
                queries.stockLines(scoped, scope.start(), scope.end(),
                        names(Set.of(MovementType.SALE_ISSUE, MovementType.SUPPLIER_RETURN))),
                queries.transferLines(scoped, scope.start(), scope.end(), names(StockSource.TRANSFER.types())),
                queries.payments(scoped, scope.start(), scope.end()),
                queries.adjustments(scoped, scope.start(), scope.end())), storeNames);
        return new ExportedFile("MotoFlow_KeToan_%s_%s.xlsx".formatted(scope.first(), scope.last()), content);
    }

    @Transactional(readOnly = true)
    @Override
    public EstimatedTaxReport estimatedTax(Integer year) {
        LocalDate today = LocalDate.now(clock);
        int wanted = year == null ? today.getYear() : year;
        // Year.MIN_VALUE: a year LocalDate cannot hold has no rules either.
        if (wanted > today.getYear() || wanted < Year.MIN_VALUE) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG374", String.valueOf(wanted));
        }
        LocalDate asOf = wanted == today.getYear() ? today : LocalDate.of(wanted, 12, 31);
        // The set in force on asOf gives the limits and bands of the whole year (plan 09/12, D5).
        HouseholdTaxRules rules = taxRules.rulesInForce(asOf).orElseThrow(() ->
                new BusinessException(HttpStatus.BAD_REQUEST, "MSG374", String.valueOf(wanted)));
        List<TaxDay> days = queries.taxDays(LocalDate.of(wanted, 1, 1).atStartOfDay(),
                asOf.plusDays(1).atStartOfDay()).stream().map(r -> new TaxDay(number(r.get("store_id")),
                ((Date) r.get("day")).toLocalDate(), number(r.get("revenue")), number(r.get("revenue_corrections")),
                number(r.get("vat")), number(r.get("vat_corrections")), number(r.get("cost")),
                number(r.get("correction_cost")), number(r.get("deposits_forfeited")), number(r.get("without_vat"))))
                .toList();
        Map<Long, String> storeNames = stores.findAllById(days.stream().map(TaxDay::storeId)
                .collect(Collectors.toSet())).stream().collect(Collectors.toMap(Store::getId, Store::getStoreName));
        // A set Admin saves "from today" counts for the whole of that day (TaxRules).
        HkdTaxEstimator.Estimate estimate = HkdTaxEstimator.estimate(days, taxRules::pitPrepayRate, rules, asOf,
                storeNames);
        EstimatedTaxReport.Rules used = new EstimatedTaxReport.Rules(rules.effectiveFrom(), rules.exemptLimit(),
                rules.monthlyFilingLimit(), rules.pitBands().stream()
                .map(b -> new EstimatedTaxReport.PitBand(b.revenueAbove(), b.rate())).toList(),
                rules.vatRate(), rules.pitPrepayRate());
        return new EstimatedTaxReport(wanted, asOf, used, estimate.quarters(), estimate.total(), estimate.thresholds(),
                estimate.ordersWithoutVat());
    }

    // ------------------------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    @Override
    public EInvoiceReport einvoices(AuthenticatedUser user, Long storeId, LocalDate from, LocalDate to,
                                    Boolean exported) {
        ReportScope scope = ReportScope.days(user, storeId, from, to, LocalDate.now(clock), stores,
                OrderEInvoices.MAX_DAYS);
        LocalDate start = household.invoiceRequiredFrom();
        LocalDate first = scope.first().isBefore(start) ? start : scope.first();
        List<EInvoiceReport.Row> rows = first.isAfter(scope.last()) ? List.of()
                : queries.einvoiceOrders(scope.storeId(), first.atStartOfDay(), scope.end(), exported).stream()
                .map(ReportServiceImpl::einvoiceRow).toList();
        int done = (int) rows.stream().filter(row -> row.buyerType() != null).count();
        long amount = rows.stream().mapToLong(EInvoiceReport.Row::amount).sum();
        return new EInvoiceReport(first, scope.last(), start, scope.storeId(), rows,
                new EInvoiceReport.Totals(rows.size(), done, rows.size() - done, amount));
    }

    private static EInvoiceReport.Row einvoiceRow(Map<String, Object> row) {
        Object type = row.get("einvoice_buyer_type");
        Object batch = row.get("einvoice_batch_id");
        return new EInvoiceReport.Row(((Number) row.get("order_id")).longValue(), time(row.get("completed_at")),
                ((Number) row.get("store_id")).longValue(), (String) row.get("store_name"),
                type == null ? null : EInvoiceBuyerType.valueOf((String) type), (String) row.get("einvoice_buyer_name"),
                (String) row.get("einvoice_buyer_tax_code"), time(row.get("einvoice_exported_at")),
                ((Number) row.get("einvoice_export_count")).intValue(),
                batch == null ? null : ((Number) batch).longValue(), ((Number) row.get("amount")).longValue(),
                (BigDecimal) row.get("vat_rate"), Boolean.TRUE.equals(row.get("open_correction")),
                Boolean.TRUE.equals(row.get("corrected_after_export")));
    }

    private static LocalDateTime time(Object value) {
        return value == null ? null : ((java.sql.Timestamp) value).toLocalDateTime();
    }

    private static List<String> names(Set<MovementType> types) {
        return types.stream().map(Enum::name).sorted().toList();
    }

    private static long[] cell(Map<Long, Map<LocalDate, long[]>> cells, Map<String, Object> row) {
        LocalDate day = ((Date) row.get("day")).toLocalDate();
        return cells.computeIfAbsent(number(row.get("store_id")), k -> new HashMap<>())
                .computeIfAbsent(day, k -> new long[15]);
    }

    private static Figures figures(long[] c, Long owed) {
        return new Figures(c[0], c[1], c[3], c[4], c[5], c[3] - c[4] + c[9] - c[10] + c[5], c[13], c[14], c[2],
                c[6], c[7], c[8], owed, c[9], c[10], c[11], c[12]);
    }

    private static Figures withOwed(Figures f, long owed) {
        return new Figures(f.completedOrders(), f.revenue(), f.orderPayments(), f.refunds(), f.debtCollected(),
                f.totalCollected(), f.cashCollected(), f.transferCollected(), f.creditSales(),
                f.revenueCorrections(), f.collectionCorrections(), f.receivableCorrections(), owed,
                f.depositsReceived(), f.depositsRefunded(), f.depositsApplied(), f.depositsForfeited());
    }

    private static GrossMarginReport.Figures margin(long[] s) {
        long margin = s[1] - s[2];
        BigDecimal rate = s[1] == 0 ? null : BigDecimal.valueOf(margin).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(s[1]), 2, RoundingMode.HALF_UP);
        return new GrossMarginReport.Figures(s[0], s[1], s[2], margin, rate, s[3], s[4], margin + s[3] - s[4], s[5]);
    }
}
