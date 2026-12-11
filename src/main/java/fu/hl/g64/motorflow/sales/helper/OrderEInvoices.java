package fu.hl.g64.motorflow.sales.helper;

import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.common.config.HouseholdProperties;
import fu.hl.g64.motorflow.partner.repository.CustomerRepository;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.sales.dto.EInvoiceBatchData;
import fu.hl.g64.motorflow.sales.dto.EInvoiceData;
import fu.hl.g64.motorflow.sales.entity.EInvoiceBatch;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.enums.CompletionType;
import fu.hl.g64.motorflow.sales.entity.enums.EInvoiceBuyerType;
import fu.hl.g64.motorflow.sales.repository.EInvoiceBatchRepository;
import fu.hl.g64.motorflow.sales.repository.EInvoiceQueries;
import fu.hl.g64.motorflow.sales.repository.SalesOrderRepository;
import fu.hl.g64.motorflow.store.entity.Store;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * E-invoice export (PM 08/12): the data the accountant needs to issue the e-invoice of a completed order on MISA
 * meInvoice (see {@link EInvoiceData}) or of a walk-in batch ({@link EInvoiceBatchData}), and whether a correction
 * stands in the way or came after the last export. One order or many are read the same way ({@link EInvoiceQueries}).
 */
@Component
@RequiredArgsConstructor
public class OrderEInvoices {

    public static final String CASH = "TM";
    public static final String BANK_TRANSFER = "CK";
    public static final String CASH_OR_TRANSFER = "TM/CK";
    /** The longest period, in days, of the e-invoice list and of a walk-in batch (MSG264). */
    public static final int MAX_DAYS = 31;

    /** Why an export counted again ({@code causes} of the answer and of SALES_ORDER_EINVOICE_REEXPORTED). */
    public static final String BUYER_CHANGED = "BUYER_CHANGED";
    public static final String CORRECTED = "CORRECTED";
    public static final String MOVED_FROM_BATCH = "MOVED_FROM_BATCH";
    /** Exported again as the other buyer type with a name: COMPANY to INDIVIDUAL or back (PM 11/12). */
    public static final String TYPE_CHANGED = "TYPE_CHANGED";

    private final EInvoiceQueries queries;
    private final SalesOrderRepository orders;
    private final StoreRepository stores;
    private final CustomerRepository customers;
    private final EInvoiceBatchRepository batches;
    private final UserAccountRepository users;
    private final HouseholdProperties household;

    /**
     * {@code open}: a correction of the order waits for approval or application (MSG379 on export).
     * {@code afterExport}: a correction was applied after the order's last export.
     */
    public record Corrections(boolean open, boolean afterExport) {
    }

    /** As the order stands in memory, which may have just been exported. */
    public Corrections corrections(SalesOrder order) {
        return corrections(order, queries.corrections(List.of(order.getId())).get(order.getId()));
    }

    /** The export data of a completed order as it stands now. */
    public EInvoiceData data(SalesOrder order) {
        Corrections corrections = corrections(order);
        List<EInvoiceData.Line> lines = lines(order);
        long total = lines.stream().mapToLong(EInvoiceData.Line::amount).sum();
        // COMPANY and INDIVIDUAL keep the buyer exported; otherwise it is prefilled from the customer or the order.
        boolean saved = order.getEinvoiceBuyerType() == EInvoiceBuyerType.COMPANY
                || order.getEinvoiceBuyerType() == EInvoiceBuyerType.INDIVIDUAL;
        EInvoiceData.Buyer buyer = saved ? saved(order) : prefill(order);
        EInvoiceData.Batch batch = order.getEinvoiceBatchId() == null ? null
                : batches.findById(order.getEinvoiceBatchId()).map(found -> new EInvoiceData.Batch(found.getId(),
                found.getDateFrom(), found.getDateTo())).orElseThrow();
        String exportedBy = order.getEinvoiceExportedBy() == null ? null
                : users.findById(order.getEinvoiceExportedBy()).map(UserAccount::getFullName).orElse(null);
        return new EInvoiceData(order.getId(), order.getStoreId(), order.getCompletedAt(), seller(order.getStoreId()),
                order.getEinvoiceBuyerType(), buyer, !saved,
                paymentMethod(order, queries.paymentMethods(List.of(order.getId())).get(order.getId())),
                lines, total, order.getEinvoiceExportCount(), order.getEinvoiceExportedAt(),
                order.getEinvoiceExportedBy(), exportedBy, batch, corrections.open(), corrections.afterExport());
    }

    /**
     * The lines with the quantity delivered after the applied corrections, those left with none dropped, numbered from
     * 1 in the order's line order.
     */
    public List<EInvoiceData.Line> lines(SalesOrder order) {
        return lines(queries.lines(List.of(order.getId())).get(order.getId()));
    }

    /**
     * A walk-in batch as it stands now: its orders oldest first, with the lines after the applied corrections; an
     * order that moved to an invoice of its own (company or individual) stays, with when it moved. {@code skipped} as given.
     */
    public EInvoiceBatchData batchData(EInvoiceBatch batch, List<EInvoiceBatchData.Skipped> skipped) {
        List<SalesOrder> rows = orders.findByEinvoiceBatchIdOrderByCompletedAtAscIdAsc(batch.getId());
        List<Long> ids = rows.stream().map(SalesOrder::getId).toList();
        Map<Long, List<EInvoiceQueries.LineRow>> lines = queries.lines(ids);
        Map<Long, Set<PaymentMethod>> methods = queries.paymentMethods(ids);
        Map<Long, EInvoiceQueries.CorrectionRow> corrections = queries.corrections(ids);
        Map<Long, LocalDateTime> moved = queries.movedFromBatchAt(ids, SalesOrderHistory.ENTITY,
                SalesOrderHistory.EINVOICE_REEXPORTED, MOVED_FROM_BATCH);
        Set<Long> people = new HashSet<>();
        people.add(batch.getCreatedBy());
        rows.forEach(order -> people.add(order.getEinvoiceExportedBy()));
        people.remove(null);
        Map<Long, String> names = users.findAllById(people).stream()
                .collect(Collectors.toMap(UserAccount::getId, UserAccount::getFullName));

        List<EInvoiceBatchData.Order> batched = new ArrayList<>();
        for (SalesOrder order : rows) {
            List<EInvoiceData.Line> own = lines(lines.get(order.getId()));
            batched.add(new EInvoiceBatchData.Order(order.getId(), order.getCompletedAt(),
                    paymentMethod(order, methods.get(order.getId())), own,
                    own.stream().mapToLong(EInvoiceData.Line::amount).sum(), order.getEinvoiceBuyerType(),
                    moved.get(order.getId()), order.getEinvoiceExportCount(), order.getEinvoiceExportedAt(),
                    order.getEinvoiceExportedBy(), names.get(order.getEinvoiceExportedBy()),
                    corrections(order, corrections.get(order.getId())).afterExport()));
        }
        return new EInvoiceBatchData(batch.getId(), batch.getStoreId(), batch.getDateFrom(), batch.getDateTo(),
                batch.getCreatedBy(), names.get(batch.getCreatedBy()), batch.getCreatedAt(),
                seller(batch.getStoreId()), batched, skipped);
    }

    /**
     * TM for cash only, CK for bank transfer only, TM/CK otherwise: an order completed on credit is TM/CK, as the rest
     * is paid later in either way, and so is one with no payment at all.
     */
    private static String paymentMethod(SalesOrder order, Set<PaymentMethod> methods) {
        if (order.getCompletionType() == CompletionType.CREDIT) {
            return CASH_OR_TRANSFER;
        }
        return paymentMethod(methods == null ? Set.of() : methods);
    }

    /** TM for cash only, CK for bank transfer only, TM/CK otherwise. */
    public static String paymentMethod(Collection<PaymentMethod> methods) {
        if (methods.size() == 1) {
            return methods.contains(PaymentMethod.CASH) ? CASH : BANK_TRANSFER;
        }
        return CASH_OR_TRANSFER;
    }

    /**
     * 13 digits without the dash get it after the 10th (0123456789-001); other tax codes are only trimmed. Null or
     * blank gives null.
     */
    public static String taxCode(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String code = value.trim();
        return code.matches("[0-9]{13}") ? code.substring(0, 10) + "-" + code.substring(10) : code;
    }

    private static Corrections corrections(SalesOrder order, EInvoiceQueries.CorrectionRow row) {
        LocalDateTime lastApplied = row == null ? null : row.lastAppliedAt();
        return new Corrections(row != null && row.open(), order.isEInvoiceExported() && lastApplied != null
                && lastApplied.isAfter(order.getEinvoiceExportedAt()));
    }

    private static List<EInvoiceData.Line> lines(List<EInvoiceQueries.LineRow> rows) {
        List<EInvoiceData.Line> lines = new ArrayList<>();
        for (EInvoiceQueries.LineRow row : rows == null ? List.<EInvoiceQueries.LineRow>of() : rows) {
            if (row.quantity() <= 0) {
                continue;
            }
            lines.add(new EInvoiceData.Line(lines.size() + 1, row.productId(), row.sku(), row.partName(), row.unit(),
                    Math.toIntExact(row.quantity()), row.unitPrice(),
                    Math.multiplyExact(row.quantity(), row.unitPrice())));
        }
        return lines;
    }

    private EInvoiceData.Seller seller(long storeId) {
        Store store = stores.findById(storeId).orElseThrow();
        return new EInvoiceData.Seller(household.taxCode(), store.getStoreName(), store.getBusinessLocationCode(),
                store.getAddress(), store.getPhone());
    }

    private static EInvoiceData.Buyer saved(SalesOrder order) {
        SalesOrder.EInvoiceBuyer buyer = order.einvoiceBuyer();
        return new EInvoiceData.Buyer(buyer.name(), buyer.taxCode(), buyer.address(), buyer.contact(), buyer.phone(),
                buyer.email());
    }

    /** The customer profile if the order has one, otherwise what the order recorded of the customer. */
    private EInvoiceData.Buyer prefill(SalesOrder order) {
        if (order.getCustomerId() != null) {
            return customers.findById(order.getCustomerId()).map(customer -> new EInvoiceData.Buyer(
                    customer.getCustomerName(), taxCode(customer.getTaxCode()), customer.getAddress(), null,
                    customer.getPhone(), null)).orElseThrow();
        }
        return new EInvoiceData.Buyer(order.getCustomerNameSnapshot(), null, order.getCustomerAddressSnapshot(), null,
                order.getCustomerPhoneSnapshot(), null);
    }
}
