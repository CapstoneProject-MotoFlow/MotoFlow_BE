package fu.hl.g64.motorflow.sales.einvoice;

import fu.hl.g64.motorflow.sales.einvoice.InvoiceIssueRequest.Buyer;
import fu.hl.g64.motorflow.sales.einvoice.InvoiceIssueRequest.Line;
import fu.hl.g64.motorflow.sales.einvoice.InvoiceIssueRequest.Seller;
import fu.hl.g64.motorflow.sales.repository.SalesInvoiceIssueRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** HKD item 2c: what the simulator refuses, and how it names and numbers invoices. */
class SimulatedInvoiceGatewayTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 8, 9, 30);

    @Test
    void anInvoiceNeedsTheHouseholdTaxCodeAndAValidBuyerTaxCode() {
        assertThatThrownBy(() -> SimulatedInvoiceGateway.check(request(null, null)))
                .isInstanceOf(InvoiceIssueException.class)
                .hasMessage("chưa có mã số thuế của hộ kinh doanh");
        assertThatThrownBy(() -> SimulatedInvoiceGateway.check(request(" ", null)))
                .isInstanceOf(InvoiceIssueException.class);
        for (String valid : List.of("0107654321", "0107654321-001", "0107654321001", " 0107654321 ")) {
            assertThatCode(() -> SimulatedInvoiceGateway.check(request("0109999999", valid)))
                    .doesNotThrowAnyException();
        }
        for (String invalid : List.of("010765432", "010765432100", "01076543AB", "0107654321-01")) {
            assertThatThrownBy(() -> SimulatedInvoiceGateway.check(request("0109999999", invalid)))
                    .isInstanceOf(InvoiceIssueException.class)
                    .hasMessage("mã số thuế người mua " + invalid.strip() + " phải có 10 hoặc 13 chữ số");
        }
        // A buyer without a tax code (a person) is fine.
        assertThatCode(() -> SimulatedInvoiceGateway.check(request("0109999999", null))).doesNotThrowAnyException();
    }

    @Test
    void eachStoreAndYearHasItsSymbolAndNumbersGoOnWithinIt() {
        assertThat(SimulatedInvoiceGateway.symbol(1, 2026)).isEqualTo("GL-2C26M1");
        assertThat(SimulatedInvoiceGateway.symbol(12, 2031)).isEqualTo("GL-2C31M12");

        SalesInvoiceIssueRepository issues = mock(SalesInvoiceIssueRepository.class);
        when(issues.maxNumber("GL-2C26M3")).thenReturn(41);
        InvoiceIssueResult result = new SimulatedInvoiceGateway(issues).issue(request("0109999999", null));
        assertThat(result.provider()).isEqualTo("SIMULATOR");
        assertThat(result.symbol()).isEqualTo("GL-2C26M3");
        assertThat(result.number()).isEqualTo(42);
        assertThat(result.taxAuthorityCode()).matches("SIM-[0-9A-F]{16}");
        assertThat(result.lookupCode()).matches("SIM-[0-9A-F]{10}");
        assertThat(result.issuedAt()).isEqualTo(AT);
        verify(issues).lockStoreNumbering(3);

        when(issues.maxNumber("GL-2C26M3")).thenReturn(99_999_999);
        assertThatThrownBy(() -> new SimulatedInvoiceGateway(issues).issue(request("0109999999", null)))
                .isInstanceOf(InvoiceIssueException.class)
                .hasMessage("ký hiệu GL-2C26M3 đã dùng hết số");
    }

    private static InvoiceIssueRequest request(String householdTaxCode, String buyerTaxCode) {
        Buyer buyer = new Buyer("Công ty TNHH Minh Long", "Gia Lâm, Hà Nội", buyerTaxCode);
        return new InvoiceIssueRequest(7, 3, AT, new Seller(householdTaxCode, "Gia Lâm", "Gia Lâm, Hà Nội", "00001"),
                buyer, List.of(new Line("Má phanh trước", "cái", 2, 100_000, 200_000)), 200_000);
    }
}
