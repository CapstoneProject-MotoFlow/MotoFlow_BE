package fu.hl.g64.motorflow.transfer.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.inventory.dto.StockAvailabilityResponse;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.transfer.dto.TransferOrderCreateRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.List;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.auth;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Legacy TransferOrder.create test cases retained outside Report 5.1 sheet mapping. */
class TransferOrderCreateExtraUnitTest extends TransferOrderUnitTestBase {

    private final AuthenticatedUser owner = auth(1, Role.OWNER, null);

    @Test
    @DisplayName("Extra A: [{P2, 1}] with P2 sellable 0 -> MSG201")
    void p2SellableZeroRefused() {
        when(inventory.availability(any(), any())).thenReturn(List.of(
                new StockAvailabilityResponse(P1, "P1", 1, "Store 1", true, 10),
                new StockAvailabilityResponse(P2, "P2", 1, "Store 1", true, 0)));

        TransferOrderCreateRequest body = new TransferOrderCreateRequest(null, 1L, 2L,
                List.of(new TransferOrderCreateRequest.Line(P2, 1, null)));

        assertBusiness(() -> service.create(owner, body), HttpStatus.BAD_REQUEST, "MSG201");
        verify(orders, never()).save(any());
        verify(lines, never()).saveAll(any());
    }
}
