package fu.hl.g64.motorflow.sales.service.impl;

import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.catalog.entity.Product;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.common.config.HouseholdProperties;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.partner.entity.Customer;
import fu.hl.g64.motorflow.partner.repository.CustomerRepository;
import fu.hl.g64.motorflow.sales.dto.SalesEInvoiceRequest;
import fu.hl.g64.motorflow.sales.dto.SalesEInvoiceResponse;
import fu.hl.g64.motorflow.sales.einvoice.InvoiceGateway;
import fu.hl.g64.motorflow.sales.einvoice.InvoiceIssueException;
import fu.hl.g64.motorflow.sales.einvoice.InvoiceIssueRequest;
import fu.hl.g64.motorflow.sales.einvoice.InvoiceIssueRequest.Buyer;
import fu.hl.g64.motorflow.sales.einvoice.InvoiceIssueRequest.Line;
import fu.hl.g64.motorflow.sales.einvoice.InvoiceIssueRequest.Seller;
import fu.hl.g64.motorflow.sales.einvoice.InvoiceIssueResult;
import fu.hl.g64.motorflow.sales.einvoice.SimulatedInvoiceGateway;
import fu.hl.g64.motorflow.sales.entity.SalesInvoiceIssue;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.SalesOrderLine;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.sales.helper.SalesOrderAccess;
import fu.hl.g64.motorflow.sales.helper.SalesOrderHistory;
import fu.hl.g64.motorflow.sales.repository.SalesInvoiceIssueRepository;
import fu.hl.g64.motorflow.sales.repository.SalesOrderLineRepository;
import fu.hl.g64.motorflow.sales.repository.SalesOrderRepository;
import fu.hl.g64.motorflow.sales.service.SalesEInvoiceService;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.entity.Store;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class SalesEInvoiceServiceImpl implements SalesEInvoiceService {

    private final SalesOrderRepository orders;
    private final SalesOrderLineRepository orderLines;
    private final SalesInvoiceIssueRepository issues;
    private final CustomerRepository customers;
    private final StoreRepository stores;
    private final ProductRepository products;
    private final UserAccountRepository users;
    private final AuditLogRepository auditLog;
    private final HouseholdProperties household;
    private final InvoiceGateway gateway;
    private final Clock clock;

    @Transactional
    @Override
    public SalesEInvoiceResponse issue(AuthenticatedUser user, long orderId, SalesEInvoiceRequest request) {
        // The order lock makes a second press wait, then find the number the first one wrote (MSG378).
        SalesOrder order = orders.findByIdForUpdate(orderId).filter(found -> !found.isDraft())
                .orElseThrow(SalesEInvoiceServiceImpl::notFound);
        // The seller first, so another store learns nothing of the order's state.
        SalesOrderAccess.requireSeller(user, order);
        if (order.getStatus() != SalesOrderStatus.COMPLETED) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG373", String.valueOf(orderId));
        }
        if (order.getInvoiceNumber() != null) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG378", String.valueOf(orderId));
        }
        boolean withBuyer = request != null && Boolean.TRUE.equals(request.buyerOnInvoice());
        InvoiceIssueRequest invoice = invoice(order, withBuyer, LocalDateTime.now(clock));
        InvoiceIssueResult result;
        try {
            result = gateway.issue(invoice);
        } catch (InvoiceIssueException refused) {
            // The transaction rolls back: nothing is kept of the attempt.
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG379", String.valueOf(orderId),
                    refused.getMessage());
        }

        Buyer buyer = invoice.buyer();
        SalesInvoiceIssue issue = issues.save(SalesInvoiceIssue.issued(orderId, order.getStoreId(), result.provider(),
                result.symbol(), result.number(), result.taxAuthorityCode(), result.lookupCode(), user.id(),
                result.issuedAt(), buyer == null ? null : buyer.name(), buyer == null ? null : buyer.address(),
                buyer == null ? null : buyer.taxCode(), payload(invoice)));
        order.recordInvoice(issue.formattedNumber(), user.id(), result.issuedAt());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("provider", issue.getProvider());
        data.put("invoice_symbol", issue.getInvoiceSymbol());
        data.put(SalesOrderHistory.INVOICE_NUMBER, issue.formattedNumber());
        auditLog.save(AuditLog.record(SalesOrderHistory.ENTITY, orderId, SalesOrderHistory.EINVOICE_ISSUED, user.id(),
                null, null, data, result.issuedAt()));
        return response(issue);
    }

    @Transactional(readOnly = true)
    @Override
    public SalesEInvoiceResponse get(AuthenticatedUser user, long orderId) {
        SalesOrder order = orders.findById(orderId).filter(found -> !found.isDraft())
                .orElseThrow(SalesEInvoiceServiceImpl::notFound);
        SalesOrderAccess.requireSeller(user, order);
        return response(issues.findBySalesOrderId(orderId).orElseThrow(SalesEInvoiceServiceImpl::notFound));
    }

    /**
     * The invoice of the order: the household's tax code and the selling store; the buyer when asked (the customer's
     * profile now, or what the order recorded of a walk-in customer); the delivered lines at their actual prices.
     */
    private InvoiceIssueRequest invoice(SalesOrder order, boolean withBuyer, LocalDateTime now) {
        Store store = stores.findById(order.getStoreId()).orElseThrow();
        Seller seller = new Seller(household.taxCode(), store.getStoreName(), store.getAddress(),
                store.getBusinessLocationCode());
        Buyer buyer = withBuyer ? buyer(order) : null;
        List<SalesOrderLine> delivered = orderLines.findBySalesOrderIdOrderByLineNoAsc(order.getId()).stream()
                .filter(line -> line.getDeliveredQty() != null && line.getDeliveredQty() > 0).toList();
        Map<Long, Product> parts = products.findAllById(delivered.stream().map(SalesOrderLine::getProductId).toList())
                .stream().collect(Collectors.toMap(Product::getId, Function.identity()));
        List<Line> lines = new ArrayList<>();
        long total = 0;
        for (SalesOrderLine line : delivered) {
            Product part = parts.get(line.getProductId());
            long amount = Math.multiplyExact((long) line.getDeliveredQty(), line.getActualUnitPrice());
            lines.add(new Line(part.getPartName(), part.getBaseUnit(), line.getDeliveredQty(),
                    line.getActualUnitPrice(), amount));
            total = Math.addExact(total, amount);
        }
        return new InvoiceIssueRequest(order.getId(), order.getStoreId(), now, seller, buyer, lines, total);
    }

    /** Null when nobody is named: an anonymous walk-in sale is "Bán cho người tiêu dùng" either way. */
    private Buyer buyer(SalesOrder order) {
        if (order.getCustomerId() != null) {
            Customer customer = customers.findById(order.getCustomerId()).orElseThrow();
            return new Buyer(customer.getCustomerName(), text(customer.getAddress()), text(customer.getTaxCode()));
        }
        String name = text(order.getCustomerNameSnapshot());
        return name == null ? null : new Buyer(name, text(order.getCustomerAddressSnapshot()), null);
    }

    private SalesEInvoiceResponse response(SalesInvoiceIssue issue) {
        Map<String, Object> payload = issue.getPayload();
        Map<?, ?> seller = (Map<?, ?>) payload.get("seller");
        List<Line> lines = ((List<?>) payload.get("lines")).stream().map(row -> (Map<?, ?>) row)
                .map(row -> new Line(str(row.get("name")), str(row.get("unit")),
                        ((Number) row.get("quantity")).intValue(), ((Number) row.get("unit_price")).longValue(),
                        ((Number) row.get("amount")).longValue()))
                .toList();
        Buyer buyer = issue.getBuyerName() == null ? null
                : new Buyer(issue.getBuyerName(), issue.getBuyerAddress(), issue.getBuyerTaxCode());
        String issuedBy = users.findById(issue.getIssuedBy()).map(UserAccount::getFullName).orElse(null);
        return new SalesEInvoiceResponse(issue.getSalesOrderId(), issue.getProvider(),
                SimulatedInvoiceGateway.PROVIDER.equals(issue.getProvider()), issue.getInvoiceSymbol(),
                issue.formattedNumber(), issue.getTaxAuthorityCode(), issue.getLookupCode(), issue.getIssuedAt(),
                issuedBy, new Seller(str(seller.get("tax_code")), str(seller.get("store_name")),
                str(seller.get("store_address")), str(seller.get("business_location_code"))), buyer, lines,
                ((Number) payload.get("total")).longValue());
    }

    /** The data sent, as kept in sales_invoice_issue.payload. */
    private static Map<String, Object> payload(InvoiceIssueRequest invoice) {
        Map<String, Object> seller = new LinkedHashMap<>();
        seller.put("tax_code", invoice.seller().taxCode());
        seller.put("store_name", invoice.seller().storeName());
        seller.put("store_address", invoice.seller().storeAddress());
        seller.put("business_location_code", invoice.seller().businessLocationCode());
        Map<String, Object> buyer = null;
        if (invoice.buyer() != null) {
            buyer = new LinkedHashMap<>();
            buyer.put("name", invoice.buyer().name());
            buyer.put("address", invoice.buyer().address());
            buyer.put("tax_code", invoice.buyer().taxCode());
        }
        List<Map<String, Object>> lines = invoice.lines().stream().map(line -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", line.name());
            row.put("unit", line.unit());
            row.put("quantity", line.quantity());
            row.put("unit_price", line.unitPrice());
            row.put("amount", line.amount());
            return row;
        }).toList();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("seller", seller);
        payload.put("buyer", buyer);
        payload.put("lines", lines);
        payload.put("total", invoice.total());
        payload.put("issued_at", invoice.issuedAt().toString());
        return payload;
    }

    private static String text(String value) {
        return StringUtils.hasText(value) ? value.strip() : null;
    }

    private static String str(Object value) {
        return value == null ? null : value.toString();
    }

    private static BusinessException notFound() {
        return new BusinessException(HttpStatus.NOT_FOUND, "MSG156");
    }
}
