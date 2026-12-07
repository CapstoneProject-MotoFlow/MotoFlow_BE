package fu.hl.g64.motorflow.sales.service.impl;

import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.sales.dto.InvoiceNumberRequest;
import fu.hl.g64.motorflow.sales.dto.InvoiceNumberResponse;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.sales.helper.SalesOrderAccess;
import fu.hl.g64.motorflow.sales.helper.SalesOrderHistory;
import fu.hl.g64.motorflow.sales.repository.SalesOrderRepository;
import fu.hl.g64.motorflow.sales.service.SalesInvoiceService;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class SalesInvoiceServiceImpl implements SalesInvoiceService {

    private static final Locale VIETNAMESE = Locale.forLanguageTag("vi");

    private final SalesOrderRepository orders;
    private final UserAccountRepository users;
    private final AuditLogRepository auditLog;
    private final MessageSource messages;
    private final Clock clock;

    @Transactional
    @Override
    public InvoiceNumberResponse record(AuthenticatedUser seller, long orderId, InvoiceNumberRequest request) {
        SalesOrder order = orders.findByIdForUpdate(orderId).filter(found -> !found.isDraft())
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG156"));
        // The seller first, so another store learns nothing of the order's state.
        SalesOrderAccess.requireSeller(seller, order);
        if (order.getStatus() != SalesOrderStatus.COMPLETED) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG373", String.valueOf(orderId));
        }
        // HKD item 2c: the gateway gave this number; changing it takes a replacement invoice (item 2d).
        if (orders.hasIssuedInvoice(orderId)) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG380", String.valueOf(orderId));
        }
        String number = request.invoiceNumber().trim();
        String old = order.getInvoiceNumber();
        if (number.equals(old)) {
            return response(order, null);
        }
        // Invoice numbers start again each year, so only the same store and year count as a repeat.
        int year = order.getCompletedAt().getYear();
        LocalDateTime from = LocalDate.of(year, 1, 1).atStartOfDay();
        List<Long> taken = orders.findInvoiceNumberTakenBy(order.getStoreId(), number, orderId, from,
                from.plusYears(1));
        String warning = taken.isEmpty() ? null : messages.getMessage("MSG372",
                new Object[] {number, String.valueOf(taken.get(0)), String.valueOf(year)}, "MSG372", VIETNAMESE);

        LocalDateTime now = LocalDateTime.now(clock);
        order.recordInvoice(number, seller.id(), now);
        auditLog.save(AuditLog.record(SalesOrderHistory.ENTITY, orderId, SalesOrderHistory.INVOICE_NUMBER_SET,
                seller.id(), null, invoiceNumber(old), invoiceNumber(number), now));
        return response(order, warning);
    }

    private InvoiceNumberResponse response(SalesOrder order, String warning) {
        String recordedBy = users.findById(order.getInvoiceRecordedBy()).map(UserAccount::getFullName).orElse(null);
        return new InvoiceNumberResponse(order.getId(), order.getInvoiceNumber(), recordedBy,
                order.getInvoiceRecordedAt(), warning);
    }

    /** {"invoice_number": value}; the value is null before the first number. */
    private static Map<String, Object> invoiceNumber(String value) {
        Map<String, Object> data = new HashMap<>();
        data.put(SalesOrderHistory.INVOICE_NUMBER, value);
        return data;
    }
}
