package fu.hl.g64.motorflow.sales.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * HKD item 2c: the invoice issued for a completed sales order through the e-invoice gateway, at most one per order.
 * The buyer details are kept as issued, so a later change of the customer leaves the invoice as it was; the payload is
 * the data sent (seller, buyer, lines, total).
 */
@Entity
@Table(name = "sales_invoice_issue")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SalesInvoiceIssue {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "sales_order_id", nullable = false, updatable = false)
    private Long salesOrderId;

    @Column(name = "store_id", nullable = false, updatable = false)
    private Long storeId;

    @Column(nullable = false, updatable = false, length = 20)
    private String provider;

    @Column(name = "invoice_symbol", nullable = false, updatable = false, length = 20)
    private String invoiceSymbol;

    @Column(name = "invoice_number", nullable = false, updatable = false)
    private Integer invoiceNumber;

    @Column(name = "tax_authority_code", nullable = false, updatable = false, length = 50)
    private String taxAuthorityCode;

    @Column(name = "lookup_code", nullable = false, updatable = false, length = 50)
    private String lookupCode;

    @Column(name = "issued_by", nullable = false, updatable = false)
    private Long issuedBy;

    @Column(name = "issued_at", nullable = false, updatable = false)
    private LocalDateTime issuedAt;

    @Column(name = "buyer_name", updatable = false, length = 150)
    private String buyerName;

    @Column(name = "buyer_address", updatable = false)
    private String buyerAddress;

    @Column(name = "buyer_tax_code", updatable = false, length = 20)
    private String buyerTaxCode;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false, columnDefinition = "jsonb")
    private Map<String, Object> payload;

    public static SalesInvoiceIssue issued(long salesOrderId, long storeId, String provider, String invoiceSymbol,
                                           int invoiceNumber, String taxAuthorityCode, String lookupCode,
                                           long issuedBy, LocalDateTime issuedAt, String buyerName,
                                           String buyerAddress, String buyerTaxCode, Map<String, Object> payload) {
        SalesInvoiceIssue issue = new SalesInvoiceIssue();
        issue.salesOrderId = salesOrderId;
        issue.storeId = storeId;
        issue.provider = provider;
        issue.invoiceSymbol = invoiceSymbol;
        issue.invoiceNumber = invoiceNumber;
        issue.taxAuthorityCode = taxAuthorityCode;
        issue.lookupCode = lookupCode;
        issue.issuedBy = issuedBy;
        issue.issuedAt = issuedAt;
        issue.buyerName = buyerName;
        issue.buyerAddress = buyerAddress;
        issue.buyerTaxCode = buyerTaxCode;
        issue.payload = payload;
        return issue;
    }

    /** The number as written on the order and printed: 8 digits, zero-padded (an invoice number has at most 8). */
    public String formattedNumber() {
        return formatNumber(invoiceNumber);
    }

    public static String formatNumber(int number) {
        return "%08d".formatted(number);
    }
}
