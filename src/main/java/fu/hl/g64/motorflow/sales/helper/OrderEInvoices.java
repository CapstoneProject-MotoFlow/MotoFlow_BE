package fu.hl.g64.motorflow.sales.helper;

import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.adjustment.repository.AdjustmentRequestRepository;
import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.common.config.HouseholdProperties;
import fu.hl.g64.motorflow.inventory.repository.StockMovementRepository;
import fu.hl.g64.motorflow.partner.repository.CustomerRepository;
import fu.hl.g64.motorflow.receivable.entity.Payment;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentStatus;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentType;
import fu.hl.g64.motorflow.sales.dto.EInvoiceData;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.SalesOrderLine;
import fu.hl.g64.motorflow.sales.entity.enums.CompletionType;
import fu.hl.g64.motorflow.sales.entity.enums.EInvoiceBuyerType;
import fu.hl.g64.motorflow.sales.repository.EInvoiceBatchRepository;
import fu.hl.g64.motorflow.sales.repository.SalesOrderLineRepository;
import fu.hl.g64.motorflow.sales.repository.SalesOrderRepository;
import fu.hl.g64.motorflow.store.entity.Store;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * E-invoice export (PM 08/12): the data the accountant needs to issue the e-invoice of a completed order on MISA
 * meInvoice (see {@link EInvoiceData}), and whether a correction stands in the way or came after the last export.
 */
@Component
@RequiredArgsConstructor
public class OrderEInvoices {

    public static final String CASH = "TM";
    public static final String BANK_TRANSFER = "CK";
    public static final String CASH_OR_TRANSFER = "TM/CK";
    /** The longest period, in days, of the e-invoice list and of a walk-in batch (MSG264). */
    public static final int MAX_DAYS = 31;

    private final SalesOrderRepository orders;
    private final SalesOrderLineRepository orderLines;
    private final ProductRepository products;
    private final StockMovementRepository movements;
    private final AdjustmentRequestRepository adjustments;
    private final OrderCollections collections;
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

    public Corrections corrections(SalesOrder order) {
        boolean open = !adjustments.findOpenCorrections(order.getId(), null, null, null).isEmpty();
        LocalDateTime lastApplied = order.isEInvoiceExported()
                ? adjustments.lastAppliedCorrectionAt(order.getId()) : null;
        return new Corrections(open, lastApplied != null && lastApplied.isAfter(order.getEinvoiceExportedAt()));
    }

    /** The export data of a completed order as it stands now. */
    public EInvoiceData data(SalesOrder order) {
        Corrections corrections = corrections(order);
        List<EInvoiceData.Line> lines = lines(order);
        long total = lines.stream().mapToLong(EInvoiceData.Line::amount).sum();
        Store store = stores.findById(order.getStoreId()).orElseThrow();
        EInvoiceData.Seller seller = new EInvoiceData.Seller(household.taxCode(), store.getStoreName(),
                store.getBusinessLocationCode(), store.getAddress(), store.getPhone());
        boolean company = order.getEinvoiceBuyerType() == EInvoiceBuyerType.COMPANY;
        EInvoiceData.Buyer buyer = company ? saved(order) : prefill(order);
        EInvoiceData.Batch batch = order.getEinvoiceBatchId() == null ? null
                : batches.findById(order.getEinvoiceBatchId()).map(found -> new EInvoiceData.Batch(found.getId(),
                found.getDateFrom(), found.getDateTo())).orElseThrow();
        String exportedBy = order.getEinvoiceExportedBy() == null ? null
                : users.findById(order.getEinvoiceExportedBy()).map(UserAccount::getFullName).orElse(null);
        return new EInvoiceData(order.getId(), order.getStoreId(), order.getCompletedAt(), seller,
                order.getEinvoiceBuyerType(), buyer, !company, paymentMethod(order),
                order.getVatRate(), lines, total, order.getEinvoiceExportCount(), order.getEinvoiceExportedAt(),
                order.getEinvoiceExportedBy(), exportedBy, batch, corrections.open(), corrections.afterExport());
    }

    /**
     * The lines with the quantity delivered after the applied corrections (as {@code DocumentCorrections} counts it),
     * those left with none dropped, numbered from 1 in the order's line order.
     */
    public List<EInvoiceData.Line> lines(SalesOrder order) {
        List<SalesOrderLine> rows = orderLines.findBySalesOrderIdOrderByLineNoAsc(order.getId());
        Map<Long, Long> corrected = new HashMap<>();
        for (Object[] row : movements.sumAppliedCorrections(order.getId(), null)) {
            corrected.merge((Long) row[0], ((Number) row[2]).longValue(), Long::sum);
        }
        Map<Long, Product> parts = products.findAllById(rows.stream().map(SalesOrderLine::getProductId).toList())
                .stream().collect(Collectors.toMap(Product::getId, Function.identity()));
        List<EInvoiceData.Line> lines = new ArrayList<>();
        for (SalesOrderLine row : rows) {
            // A correction putting units back (+) means fewer were delivered.
            long quantity = (row.getDeliveredQty() == null ? 0 : row.getDeliveredQty())
                    - corrected.getOrDefault(row.getProductId(), 0L);
            if (quantity <= 0) {
                continue;
            }
            Product part = parts.get(row.getProductId());
            lines.add(new EInvoiceData.Line(lines.size() + 1, part.getId(), part.getSku(), part.getPartName(),
                    part.getBaseUnit(), (int) quantity, row.getActualUnitPrice(),
                    Math.multiplyExact(quantity, row.getActualUnitPrice())));
        }
        return lines;
    }

    /**
     * TM, CK or TM/CK from the verified payments of the order and, when it took a deposit, the verified deposits of the
     * order and of the waiting order it was split from. Refunds and debt payments do not count. An order completed on
     * credit is TM/CK, as the rest is paid later in either way; so is one with no payment at all.
     */
    String paymentMethod(SalesOrder order) {
        if (order.getCompletionType() == CompletionType.CREDIT) {
            return CASH_OR_TRANSFER;
        }
        Set<PaymentMethod> methods = EnumSet.noneOf(PaymentMethod.class);
        OrderCollections.Money own = collections.of(order);
        methods.addAll(methods(own, PaymentType.ORDER_PAYMENT));
        if (order.getDepositAppliedAmount() > 0) {
            methods.addAll(methods(own, PaymentType.DEPOSIT));
            if (order.getSplitFromOrderId() != null) {
                orders.findById(order.getSplitFromOrderId())
                        .ifPresent(parent -> methods.addAll(methods(collections.of(parent), PaymentType.DEPOSIT)));
            }
        }
        return paymentMethod(methods);
    }

    /** TM for cash only, CK for bank transfer only, TM/CK otherwise. */
    public static String paymentMethod(Collection<PaymentMethod> methods) {
        if (methods.size() == 1) {
            return methods.contains(PaymentMethod.CASH) ? CASH : BANK_TRANSFER;
        }
        return CASH_OR_TRANSFER;
    }

    private static Set<PaymentMethod> methods(OrderCollections.Money money, PaymentType type) {
        Set<PaymentMethod> methods = EnumSet.noneOf(PaymentMethod.class);
        for (Payment row : money.rows()) {
            if (row.getPaymentType() == type && row.getStatus() == PaymentStatus.VERIFIED
                    && money.amountOf(row) > 0) {
                methods.add(row.getPaymentMethod());
            }
        }
        return methods;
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
