package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.receivable.entity.enums.PaymentMethod;
import fu.hl.g64.motorflow.sales.helper.OrderEInvoices;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** E-invoice export (PM 08/12): the payment method and the buyer's tax code as the accountant's file shows them. */
class OrderEInvoicesTest {

    @Test
    void oneMethodNamesItAndAnythingElseIsCashOrTransfer() {
        assertThat(OrderEInvoices.paymentMethod(List.of(PaymentMethod.CASH))).isEqualTo("TM");
        assertThat(OrderEInvoices.paymentMethod(List.of(PaymentMethod.BANK_TRANSFER))).isEqualTo("CK");
        assertThat(OrderEInvoices.paymentMethod(EnumSet.of(PaymentMethod.CASH, PaymentMethod.BANK_TRANSFER)))
                .isEqualTo("TM/CK");
        // All on credit: how the customer will pay is not known yet.
        assertThat(OrderEInvoices.paymentMethod(List.of())).isEqualTo("TM/CK");
    }

    @Test
    void thirteenDigitsGetTheirDashAndBlankIsNoTaxCode() {
        assertThat(OrderEInvoices.taxCode(" 0101234567001 ")).isEqualTo("0101234567-001");
        assertThat(OrderEInvoices.taxCode("0101234567-001")).isEqualTo("0101234567-001");
        assertThat(OrderEInvoices.taxCode("0101234567")).isEqualTo("0101234567");
        assertThat(OrderEInvoices.taxCode("001099012345")).isEqualTo("001099012345");
        assertThat(OrderEInvoices.taxCode("  ")).isNull();
        assertThat(OrderEInvoices.taxCode(null)).isNull();
    }
}
