package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.sales.dto.EInvoiceData;
import fu.hl.g64.motorflow.sales.dto.EInvoiceExport;
import fu.hl.g64.motorflow.sales.dto.EInvoiceIndividualRequest;
import fu.hl.g64.motorflow.sales.entity.SalesOrder;
import fu.hl.g64.motorflow.sales.entity.enums.EInvoiceBuyerType;
import fu.hl.g64.motorflow.sales.entity.enums.PriceType;
import fu.hl.g64.motorflow.sales.entity.enums.SalesOrderStatus;
import fu.hl.g64.motorflow.sales.helper.OrderEInvoices;
import fu.hl.g64.motorflow.sales.helper.SalesOrderHistory;
import fu.hl.g64.motorflow.sales.repository.EInvoiceBatchRepository;
import fu.hl.g64.motorflow.sales.repository.SalesOrderRepository;
import fu.hl.g64.motorflow.sales.service.impl.EInvoiceServiceImpl;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.ArgumentCaptor;
import org.springframework.context.MessageSource;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.CLOCK;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Report 5.1, sheet EInvoiceService.exportToIndividual (PM 11/12): EInvoiceServiceImpl.exportToIndividual(seller,
 * orderId, request). Order 3 of store 2 is completed; Branch Manager 21 sells at store 2, 31 at store 3. The request's
 * field checks (name required, 10 or 12 digits) are the controller's and are tested through the API.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class EInvoiceExportToIndividualUnitTest {

    private static final String NAME = "Nguyễn Văn An";

    private final SalesOrderRepository orders = mock(SalesOrderRepository.class);
    private final EInvoiceBatchRepository batches = mock(EInvoiceBatchRepository.class);
    private final OrderEInvoices einvoices = mock(OrderEInvoices.class);
    private final AuditLogRepository auditLog = mock(AuditLogRepository.class);
    private final MessageSource messages = mock(MessageSource.class);
    private final EInvoiceServiceImpl service = new EInvoiceServiceImpl(orders, batches, einvoices, auditLog, messages,
            CLOCK);

    private final AuthenticatedUser manager2 = auth(21, Role.BRANCH_MANAGER, 2L);
    private final AuthenticatedUser manager3 = auth(31, Role.BRANCH_MANAGER, 3L);
    private final AuthenticatedUser staff2 = auth(22, Role.STAFF, 2L);
    private final AuthenticatedUser owner = auth(1, Role.OWNER, null);

    private SalesOrder order3;

    @BeforeEach
    void completedOrder3() {
        order3 = withId(SalesOrder.create(2L, new SalesOrder.Customer(null, null, null, null), PriceType.RETAIL,
                BigDecimal.ZERO.setScale(2), null, 21L, NOW.minusHours(1)), 3L);
        with(order3, "status", SalesOrderStatus.COMPLETED);
        when(orders.findByIdForUpdate(3L)).thenReturn(Optional.of(order3));
        when(einvoices.corrections(any())).thenReturn(new OrderEInvoices.Corrections(false, false));
        when(einvoices.lines(any())).thenReturn(List.of(new EInvoiceData.Line(1, 5L, "NHOT-01", "Nhớt", "chai", 1,
                85_000, 85_000)));
    }

    private static EInvoiceIndividualRequest request(String name, String taxCode, String phone, String reason) {
        return new EInvoiceIndividualRequest(name, taxCode, null, phone, null, reason);
    }

    private AuditLog savedAudit() {
        ArgumentCaptor<AuditLog> entry = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLog).save(entry.capture());
        return entry.getValue();
    }

    @Test
    @DisplayName("UTCID01 N: name only, first export -> INDIVIDUAL, count 1, EINVOICE_EXPORTED with buyer_type")
    void utcid01_nameOnlyFirstExport() {
        EInvoiceExport answer = service.exportToIndividual(manager2, 3L, request(" " + NAME + " ", " ", null, null));

        assertThat(answer.counted()).isTrue();
        assertThat(answer.causes()).isEmpty();
        assertThat(answer.warning()).isNull();
        assertThat(order3.getEinvoiceBuyerType()).isEqualTo(EInvoiceBuyerType.INDIVIDUAL);
        assertThat(order3.einvoiceBuyer()).isEqualTo(new SalesOrder.EInvoiceBuyer(NAME, null, null, null, null,
                null));
        assertThat(order3.getEinvoiceExportCount()).isEqualTo(1);
        assertThat(order3.getEinvoiceExportedBy()).isEqualTo(21L);
        AuditLog audit = savedAudit();
        assertThat(audit.getAction()).isEqualTo(SalesOrderHistory.EINVOICE_EXPORTED);
        assertThat(audit.getNewData()).containsEntry("buyer_type", "INDIVIDUAL").containsEntry("buyer_name", NAME);
    }

    @Test
    @DisplayName("UTCID02 N: Owner, 12-digit personal number and phone -> saved as given")
    void utcid02_ownerWithPersonalNumber() {
        service.exportToIndividual(owner, 3L, request(NAME, "001099012345", "0912345678", null));

        assertThat(order3.einvoiceBuyer()).isEqualTo(new SalesOrder.EInvoiceBuyer(NAME, "001099012345", null, null,
                "0912345678", null));
    }

    @Test
    @DisplayName("UTCID03 N: same details again -> counted false, nothing recorded")
    void utcid03_sameDetailsAgain() {
        service.exportToIndividual(manager2, 3L, request(NAME, null, null, null));

        EInvoiceExport again = service.exportToIndividual(manager2, 3L, request(NAME, null, null, null));

        assertThat(again.counted()).isFalse();
        assertThat(order3.getEinvoiceExportCount()).isEqualTo(1);
        verify(auditLog).save(any());
    }

    @Test
    @DisplayName("UTCID04 N: from COMPANY -> TYPE_CHANGED, contact cleared, old buyer_type COMPANY, reason kept")
    void utcid04_fromCompany() {
        order3.exportEInvoiceToCompany(new SalesOrder.EInvoiceBuyer("Công ty Minh An", "0101234567", "Hà Nội",
                "Chị Lan", null, null), 21L, NOW.minusMinutes(30));

        EInvoiceExport answer = service.exportToIndividual(manager2, 3L, request(NAME, null, null, "Khách đổi ý"));

        assertThat(answer.causes()).containsExactly(OrderEInvoices.BUYER_CHANGED, OrderEInvoices.TYPE_CHANGED);
        assertThat(answer.changedFields()).containsExactly("name", "taxCode", "address", "contact");
        assertThat(order3.getEinvoiceBuyerType()).isEqualTo(EInvoiceBuyerType.INDIVIDUAL);
        assertThat(order3.einvoiceBuyer().contact()).isNull();
        assertThat(order3.getEinvoiceExportCount()).isEqualTo(2);
        AuditLog audit = savedAudit();
        assertThat(audit.getAction()).isEqualTo(SalesOrderHistory.EINVOICE_REEXPORTED);
        assertThat(audit.getReason()).isEqualTo("Khách đổi ý");
        assertThat(audit.getOldData()).containsEntry("buyer_type", "COMPANY");
        assertThat(audit.getNewData()).containsEntry("buyer_type", "INDIVIDUAL");
    }

    @Test
    @DisplayName("UTCID05 A: order not completed -> 409 MSG378, nothing recorded")
    void utcid05_notCompleted() {
        with(order3, "status", SalesOrderStatus.CONFIRMED);

        assertBusiness(() -> service.exportToIndividual(manager2, 3L, request(NAME, null, null, null)),
                HttpStatus.CONFLICT, "MSG378");
        verify(auditLog, never()).save(any());
    }

    @Test
    @DisplayName("UTCID06 A: Branch Manager of store 3 -> 403 MSG05")
    void utcid06_otherStore() {
        assertBusiness(() -> service.exportToIndividual(manager3, 3L, request(NAME, null, null, null)),
                HttpStatus.FORBIDDEN, "MSG05");
        assertThat(order3.getEinvoiceBuyerType()).isNull();
    }

    @Test
    @DisplayName("UTCID07 A: Staff of store 2 -> 403 MSG05")
    void utcid07_staff() {
        assertBusiness(() -> service.exportToIndividual(staff2, 3L, request(NAME, null, null, null)),
                HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID08 A: a correction waits -> 409 MSG379")
    void utcid08_correctionWaits() {
        when(einvoices.corrections(any())).thenReturn(new OrderEInvoices.Corrections(true, false));

        assertBusiness(() -> service.exportToIndividual(manager2, 3L, request(NAME, null, null, null)),
                HttpStatus.CONFLICT, "MSG379");
    }

    @Test
    @DisplayName("UTCID09 A: nothing left to invoice -> 409 MSG382")
    void utcid09_nothingLeft() {
        when(einvoices.lines(any())).thenReturn(List.of());

        assertBusiness(() -> service.exportToIndividual(manager2, 3L, request(NAME, null, null, null)),
                HttpStatus.CONFLICT, "MSG382");
    }

    @Test
    @DisplayName("UTCID10 A: order 99 not found -> 404 MSG156")
    void utcid10_notFound() {
        assertBusiness(() -> service.exportToIndividual(manager2, 99L, request(NAME, null, null, null)),
                HttpStatus.NOT_FOUND, "MSG156");
    }
}
