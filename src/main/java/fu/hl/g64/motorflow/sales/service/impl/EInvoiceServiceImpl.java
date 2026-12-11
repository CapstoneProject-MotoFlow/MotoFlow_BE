package fu.hl.g64.motorflow.sales.service.impl;

import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.sales.dto.EInvoiceBuyerRequest;
import fu.hl.g64.motorflow.sales.dto.EInvoiceData;
import fu.hl.g64.motorflow.sales.dto.EInvoiceExport;
import fu.hl.g64.motorflow.sales.dto.EInvoiceIndividualRequest;
import fu.hl.g64.motorflow.sales.entity.EInvoiceBatch;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.enums.EInvoiceBuyerType;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.sales.helper.OrderEInvoices;
import fu.hl.g64.motorflow.sales.helper.SalesOrderAccess;
import fu.hl.g64.motorflow.sales.helper.SalesOrderHistory;
import fu.hl.g64.motorflow.sales.repository.EInvoiceBatchRepository;
import fu.hl.g64.motorflow.sales.repository.SalesOrderRepository;
import fu.hl.g64.motorflow.sales.service.EInvoiceService;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
public class EInvoiceServiceImpl implements EInvoiceService {

    private static final Locale VIETNAMESE = Locale.forLanguageTag("vi");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    /** The audit key of the buyer type an export used (COMPANY or INDIVIDUAL), PM 11/12. */
    private static final String BUYER_TYPE = SalesOrderHistory.BUYER_TYPE;

    /** The buyer details: the name the answer and history use, and how to read it from the order. */
    private static final Map<String, Function<SalesOrder.EInvoiceBuyer, String>> FIELDS = fields();

    private final SalesOrderRepository orders;
    private final EInvoiceBatchRepository batches;
    private final OrderEInvoices einvoices;
    private final AuditLogRepository auditLog;
    private final MessageSource messages;
    private final Clock clock;

    @Transactional(readOnly = true)
    @Override
    public EInvoiceData get(AuthenticatedUser seller, long orderId) {
        SalesOrder order = orders.findById(orderId).filter(found -> !found.isDraft())
                .orElseThrow(EInvoiceServiceImpl::notFound);
        requireCompletedOf(seller, order);
        return einvoices.data(order);
    }

    @Transactional
    @Override
    public EInvoiceExport exportToCompany(AuthenticatedUser seller, long orderId, EInvoiceBuyerRequest request) {
        return exportWithBuyer(seller, orderId, EInvoiceBuyerType.COMPANY, buyer(request), request.reason());
    }

    @Transactional
    @Override
    public EInvoiceExport exportToIndividual(AuthenticatedUser seller, long orderId,
                                             EInvoiceIndividualRequest request) {
        return exportWithBuyer(seller, orderId, EInvoiceBuyerType.INDIVIDUAL, buyer(request), request.reason());
    }

    /**
     * The export of an order on its own, with the buyer of {@code type} (COMPANY or INDIVIDUAL): the first time, again
     * after a change of the buyer (BUYER_CHANGED), of the buyer type (TYPE_CHANGED) or a correction applied since the
     * last export (CORRECTED), or out of a walk-in batch (MOVED_FROM_BATCH, warning MSG381). The history records the
     * buyer type in {@code buyer_type}.
     */
    private EInvoiceExport exportWithBuyer(AuthenticatedUser seller, long orderId, EInvoiceBuyerType type,
                                           SalesOrder.EInvoiceBuyer buyer, String reason) {
        SalesOrder order = exportable(seller, orderId);
        boolean corrected = einvoices.corrections(order).afterExport();
        EInvoiceBuyerType before = order.getEinvoiceBuyerType();
        boolean ownBefore = before == EInvoiceBuyerType.COMPANY || before == EInvoiceBuyerType.INDIVIDUAL;
        boolean typeChanged = ownBefore && before != type;
        SalesOrder.EInvoiceBuyer old = order.einvoiceBuyer();
        List<String> changed = ownBefore ? changes(old, buyer) : List.of();
        List<String> causes = new ArrayList<>();
        if (!changed.isEmpty()) {
            causes.add(OrderEInvoices.BUYER_CHANGED);
        }
        if (typeChanged) {
            causes.add(OrderEInvoices.TYPE_CHANGED);
        }
        if (corrected) {
            causes.add(OrderEInvoices.CORRECTED);
        }
        if (before == EInvoiceBuyerType.CONSUMER) {
            causes.add(OrderEInvoices.MOVED_FROM_BATCH);
        }
        if (before != null && causes.isEmpty()) {
            // Nothing changed since the last export: the file is only downloaded again.
            return new EInvoiceExport(einvoices.data(order), false, List.of(), List.of(), null);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        if (type == EInvoiceBuyerType.COMPANY) {
            order.exportEInvoiceToCompany(buyer, seller.id(), now);
        } else {
            order.exportEInvoiceToIndividual(buyer, seller.id(), now);
        }
        if (before == null) {
            Map<String, Object> after = values(buyer, FIELDS.keySet());
            after.put(BUYER_TYPE, type.name());
            auditLog.save(AuditLog.record(SalesOrderHistory.ENTITY, orderId, SalesOrderHistory.EINVOICE_EXPORTED,
                    seller.id(), null, null, after, now));
        } else {
            Map<String, Object> after = values(buyer, before == EInvoiceBuyerType.CONSUMER ? FIELDS.keySet() : changed);
            after.put(BUYER_TYPE, type.name());
            after.put("causes", causes);
            if (before == EInvoiceBuyerType.CONSUMER) {
                after.put("einvoice_batch_id", order.getEinvoiceBatchId());
            }
            Map<String, Object> beforeData = changed.isEmpty() ? new LinkedHashMap<>() : values(old, changed);
            if (typeChanged) {
                beforeData.put(BUYER_TYPE, before.name());
            }
            auditLog.save(AuditLog.record(SalesOrderHistory.ENTITY, orderId, SalesOrderHistory.EINVOICE_REEXPORTED,
                    seller.id(), blankToNull(reason), beforeData.isEmpty() ? null : beforeData, after, now));
        }
        String warning = before == EInvoiceBuyerType.CONSUMER ? movedFromBatch(order) : null;
        return new EInvoiceExport(einvoices.data(order), true, changed, causes, warning);
    }

    @Transactional
    @Override
    public EInvoiceExport exportAgainAsConsumer(AuthenticatedUser seller, long orderId) {
        SalesOrder order = exportable(seller, orderId);
        if (order.getEinvoiceBuyerType() != EInvoiceBuyerType.CONSUMER) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG383", String.valueOf(orderId));
        }
        if (!einvoices.corrections(order).afterExport()) {
            return new EInvoiceExport(einvoices.data(order), false, List.of(), List.of(), null);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        order.exportEInvoiceAgainAsConsumer(seller.id(), now);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("causes", List.of(OrderEInvoices.CORRECTED));
        after.put("einvoice_batch_id", order.getEinvoiceBatchId());
        auditLog.save(AuditLog.record(SalesOrderHistory.ENTITY, orderId, SalesOrderHistory.EINVOICE_REEXPORTED,
                seller.id(), null, null, after, now));
        return new EInvoiceExport(einvoices.data(order), true, List.of(), List.of(OrderEInvoices.CORRECTED), null);
    }

    /**
     * The order locked for the export, so a correction cannot start or apply meanwhile: a completed order of the
     * seller's store (MSG05 for anyone else, MSG378 before completion) with no correction waiting (MSG379) and
     * something left to invoice (MSG382).
     */
    private SalesOrder exportable(AuthenticatedUser seller, long orderId) {
        SalesOrder order = orders.findByIdForUpdate(orderId).filter(found -> !found.isDraft())
                .orElseThrow(EInvoiceServiceImpl::notFound);
        requireCompletedOf(seller, order);
        if (einvoices.corrections(order).open()) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG379", String.valueOf(orderId));
        }
        if (einvoices.lines(order).isEmpty()) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG382", String.valueOf(orderId));
        }
        return order;
    }

    private static void requireCompletedOf(AuthenticatedUser seller, SalesOrder order) {
        // The seller first, so another store learns nothing of the order's state.
        SalesOrderAccess.requireSeller(seller, order);
        if (order.getStatus() != SalesOrderStatus.COMPLETED) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG378", String.valueOf(order.getId()));
        }
    }

    /** MSG381: the walk-in batch the order left, so the seller tells the accountant. */
    private String movedFromBatch(SalesOrder order) {
        EInvoiceBatch batch = batches.findById(order.getEinvoiceBatchId()).orElseThrow();
        String days = batch.getDateFrom().equals(batch.getDateTo()) ? batch.getDateFrom().format(DAY)
                : batch.getDateFrom().format(DAY) + " – " + batch.getDateTo().format(DAY);
        return messages.getMessage("MSG381", new Object[] {String.valueOf(order.getId()),
                String.valueOf(batch.getId()), days}, "MSG381", VIETNAMESE);
    }

    /** The request trimmed, blanks as null, a 13-digit tax code with its dash. */
    private static SalesOrder.EInvoiceBuyer buyer(EInvoiceBuyerRequest request) {
        return new SalesOrder.EInvoiceBuyer(blankToNull(request.name()), OrderEInvoices.taxCode(request.taxCode()),
                blankToNull(request.address()), blankToNull(request.contact()), blankToNull(request.phone()),
                blankToNull(request.email()));
    }

    /** The request trimmed, blanks as null; no contact. A 10- or 12-digit number is kept as it is. */
    private static SalesOrder.EInvoiceBuyer buyer(EInvoiceIndividualRequest request) {
        return new SalesOrder.EInvoiceBuyer(blankToNull(request.name()), OrderEInvoices.taxCode(request.taxCode()),
                blankToNull(request.address()), null, blankToNull(request.phone()), blankToNull(request.email()));
    }

    private static List<String> changes(SalesOrder.EInvoiceBuyer old, SalesOrder.EInvoiceBuyer now) {
        return FIELDS.entrySet().stream()
                .filter(field -> !Objects.equals(field.getValue().apply(old), field.getValue().apply(now)))
                .map(Map.Entry::getKey).toList();
    }

    /** {"buyer_name": …, …} of the fields given; a value may be null. */
    private static Map<String, Object> values(SalesOrder.EInvoiceBuyer buyer, Iterable<String> fields) {
        Map<String, Object> data = new LinkedHashMap<>();
        for (String field : fields) {
            data.put("buyer_" + snake(field), FIELDS.get(field).apply(buyer));
        }
        return data;
    }

    private static String snake(String field) {
        return field.replaceAll("([A-Z])", "_$1").toLowerCase(Locale.ROOT);
    }

    private static Map<String, Function<SalesOrder.EInvoiceBuyer, String>> fields() {
        Map<String, Function<SalesOrder.EInvoiceBuyer, String>> fields = new LinkedHashMap<>();
        fields.put("name", SalesOrder.EInvoiceBuyer::name);
        fields.put("taxCode", SalesOrder.EInvoiceBuyer::taxCode);
        fields.put("address", SalesOrder.EInvoiceBuyer::address);
        fields.put("contact", SalesOrder.EInvoiceBuyer::contact);
        fields.put("phone", SalesOrder.EInvoiceBuyer::phone);
        fields.put("email", SalesOrder.EInvoiceBuyer::email);
        return fields;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static BusinessException notFound() {
        return new BusinessException(HttpStatus.NOT_FOUND, "MSG156");
    }
}
