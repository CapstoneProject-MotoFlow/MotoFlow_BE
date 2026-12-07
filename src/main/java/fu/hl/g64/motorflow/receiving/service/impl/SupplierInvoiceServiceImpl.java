package fu.hl.g64.motorflow.receiving.service.impl;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.receiving.dto.SupplierInvoiceRequest;
import fu.hl.g64.motorflow.receiving.dto.SupplierInvoiceResult;
import fu.hl.g64.motorflow.receiving.dto.SupplierInvoiceResult.Warning;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNote;
import fu.hl.g64.motorflow.receiving.entity.GoodsReceiptNoteLine;
import fu.hl.g64.motorflow.receiving.entity.PurchaseOrder;
import fu.hl.g64.motorflow.receiving.entity.enums.ExcessDecision;
import fu.hl.g64.motorflow.receiving.entity.enums.GoodsReceiptNoteStatus;
import fu.hl.g64.motorflow.receiving.entity.enums.ReceiptType;
import fu.hl.g64.motorflow.receiving.helper.GoodsReceiptViews;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteLineRepository;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteRepository;
import fu.hl.g64.motorflow.receiving.repository.PurchaseOrderRepository;
import fu.hl.g64.motorflow.receiving.service.SupplierInvoiceService;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class SupplierInvoiceServiceImpl implements SupplierInvoiceService {

    private static final Locale VIETNAMESE = Locale.forLanguageTag("vi");
    private static final String AUDIT_ENTITY = "GOODS_RECEIPT_NOTE";
    /** audit_log.action of a recorded or changed supplier invoice, with the invoice before and after. */
    public static final String SUPPLIER_INVOICE_SET = "SUPPLIER_INVOICE_SET";
    /** NĐ 68 Điều 6.1: a purchase from this amount paid in cash is not a deductible cost. */
    private static final long CASH_LIMIT = 5_000_000;

    private final GoodsReceiptNoteRepository receipts;
    private final GoodsReceiptNoteLineRepository receiptLines;
    private final PurchaseOrderRepository orders;
    private final GoodsReceiptViews views;
    private final AuditLogRepository auditLog;
    private final MessageSource messages;
    private final Clock clock;

    @Transactional
    @Override
    public SupplierInvoiceResult record(AuthenticatedUser user, long receiptId, SupplierInvoiceRequest request) {
        GoodsReceiptNote receipt = receipts.findByIdForUpdate(receiptId)
                .filter(found -> found.getReceiptType() == ReceiptType.SUPPLIER_DELIVERY)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG132"));
        PurchaseOrder order = orders.findById(receipt.getPurchaseOrderId()).orElseThrow();
        boolean allowed = user.role() == Role.OWNER || (user.role() == Role.BRANCH_MANAGER
                && Objects.equals(user.storeId(), order.getStoreId()));
        if (!allowed) {
            throw new BusinessException(HttpStatus.FORBIDDEN, "MSG05");
        }

        Map<String, Object> before = receipt.getSupplierInvoiceNumber() == null ? null : snapshot(receipt);
        // 8 and 8.00 are the same rate: keep the scale of the column, so that sending it again changes nothing.
        BigDecimal vatRate = request.vatRate() == null ? null : request.vatRate().setScale(2);
        receipt.recordSupplierInvoice(request.invoiceNumber().strip(), request.invoiceDate(),
                request.amountBeforeTax(), vatRate, request.vatAmount(), request.total(), request.paymentMethod());
        Map<String, Object> after = snapshot(receipt);
        if (!after.equals(before)) {
            auditLog.save(AuditLog.record(AUDIT_ENTITY, receiptId, SUPPLIER_INVOICE_SET, user.id(), null, before,
                    after, LocalDateTime.now(clock)));
        }
        return new SupplierInvoiceResult(views.detail(user, receipt, order), warnings(receipt));
    }

    /** What looks wrong in the invoice recorded; none stops it. */
    private List<Warning> warnings(GoodsReceiptNote receipt) {
        List<Warning> warnings = new ArrayList<>();
        long total = receipt.getSupplierInvoiceTotal();
        Long beforeTax = receipt.getSupplierInvoiceAmountBeforeTax();
        Long vat = receipt.getSupplierInvoiceVatAmount();
        if (beforeTax != null && vat != null && beforeTax + vat != total) {
            warnings.add(warning("MSG375", money(beforeTax), money(vat), money(total)));
        }
        // The amount of the delivery is final once confirmed and every excess decided (review 07/12, R-02): before
        // that, an invoice for the excess too would look wrong until the Owner accepts it.
        Long amount = receipt.getStatus() == GoodsReceiptNoteStatus.CONFIRMED ? amountOf(receipt.getId()) : null;
        if (amount != null && total != amount) {
            warnings.add(warning("MSG376"));
        }
        if (receipt.getSupplierPaymentMethod() == PaymentMethod.CASH && total >= CASH_LIMIT) {
            warnings.add(warning("MSG377"));
        }
        return warnings;
    }

    /**
     * Passed goods less excess Owner did not accept, at the PO price: the amount printed on the receipt note. Null
     * while some excess still waits for the Owner, as the amount is not final yet.
     */
    private Long amountOf(long receiptId) {
        long amount = 0;
        for (GoodsReceiptNoteLine line : receiptLines.findByGoodsReceiptNoteIdOrderByIdAsc(receiptId)) {
            if (line.getExcessDecision() == ExcessDecision.AWAITING_OWNER) {
                return null;
            }
            int quantity = line.acceptedQty()
                    + (line.getExcessDecision() == ExcessDecision.ACCEPTED ? line.getExcessQty() : 0);
            amount += (long) quantity * (line.getUnitPrice() == null ? 0 : line.getUnitPrice());
        }
        return amount;
    }

    private Warning warning(String code, Object... args) {
        return new Warning(code, messages.getMessage(code, args, code, VIETNAMESE));
    }

    private static String money(long amount) {
        return NumberFormat.getIntegerInstance(VIETNAMESE).format(amount);
    }

    /** The invoice as kept in audit_log. */
    private static Map<String, Object> snapshot(GoodsReceiptNote receipt) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("supplier_invoice_number", receipt.getSupplierInvoiceNumber());
        data.put("supplier_invoice_date", String.valueOf(receipt.getSupplierInvoiceDate()));
        data.put("supplier_invoice_amount_before_tax", receipt.getSupplierInvoiceAmountBeforeTax());
        BigDecimal rate = receipt.getSupplierInvoiceVatRate();
        data.put("supplier_invoice_vat_rate", rate == null ? null : rate.toPlainString());
        data.put("supplier_invoice_vat_amount", receipt.getSupplierInvoiceVatAmount());
        data.put("supplier_invoice_total", receipt.getSupplierInvoiceTotal());
        data.put("supplier_payment_method", receipt.getSupplierPaymentMethod().name());
        return data;
    }
}
