package fu.hl.g64.motorflow.sales.unit;

import fu.hl.g64.motorflow.sales.helper.OrderPricing;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** HKD item 2a: the VAT included in an order total, rounded half up to the đồng as V32 and the seed do. */
class OrderPricingVatTest {

    @Test
    void theVatIsRoundedHalfUpToTheDong() {
        // 1,234,550 × 1% = 12,345.5
        assertThat(OrderPricing.vatAmount(1_234_550, BigDecimal.ONE)).isEqualTo(12_346);
        assertThat(OrderPricing.vatAmount(1_234_549, BigDecimal.ONE)).isEqualTo(12_345);
        // 85,000 × 1.01% = 858.5
        assertThat(OrderPricing.vatAmount(85_000, new BigDecimal("1.01"))).isEqualTo(859);
        assertThat(OrderPricing.vatAmount(285_000, new BigDecimal("1.00"))).isEqualTo(2_850);
    }

    @Test
    void nothingIsDueOnANilTotalOrAtANilRate() {
        assertThat(OrderPricing.vatAmount(0, BigDecimal.ONE)).isZero();
        assertThat(OrderPricing.vatAmount(1_234_550, BigDecimal.ZERO)).isZero();
    }
}
