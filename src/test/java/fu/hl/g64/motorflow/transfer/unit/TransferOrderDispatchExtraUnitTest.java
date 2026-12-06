package fu.hl.g64.motorflow.transfer.unit;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.operation.entity.WarehouseTask;
import fu.hl.g64.motorflow.operation.entity.enums.TaskType;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.transfer.dto.TransferDispatchRequest;
import fu.hl.g64.motorflow.transfer.dto.TransferOrderDetailResponse;
import fu.hl.g64.motorflow.transfer.entity.TransferOrder;
import fu.hl.g64.motorflow.transfer.entity.TransferOrderLine;
import fu.hl.g64.motorflow.transfer.entity.enums.TransferOrderStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static fu.hl.g64.motorflow.support.unit.UnitFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.auth;
import static fu.hl.g64.motorflow.support.unit.UnitFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Legacy TransferOrder.dispatch test cases retained outside Report 5.1 sheet mapping. */
class TransferOrderDispatchExtraUnitTest extends TransferOrderUnitTestBase {

    private final AuthenticatedUser sourceBm = auth(11, Role.BRANCH_MANAGER, 1L);
    private TransferOrder order;
    private WarehouseTask preparation;
    private final List<TransferOrderLine> orderLines = new ArrayList<>();

    @BeforeEach
    void defaultData() {
        order = withId(TransferOrder.create(null, 1L, 2L, 1L, NOW), 1);
        TransferOrderLine line = TransferOrderLine.create(1L, P1, 5, null);
        line.recordPrepared(5);
        orderLines.add(line);
        preparation = WarehouseTask.assign(TaskType.DISPATCH_PREPARATION, 1, 1, 31, 11, NOW);
        preparation.submitResult(NOW);
        when(orders.findByIdForUpdate(anyLong())).thenReturn(Optional.empty());
        when(orders.findByIdForUpdate(1L)).thenReturn(Optional.of(order));
        when(tasks.findOpenForUpdate(TaskType.DISPATCH_PREPARATION, 1L)).thenAnswer(inv -> Optional.of(preparation));
        when(lines.findByTransferOrderIdOrderByProductId(1L)).thenAnswer(inv -> List.copyOf(orderLines));
    }

    private static TransferDispatchRequest body(long... productQty) {
        List<TransferDispatchRequest.Line> items = new ArrayList<>();
        for (int i = 0; i < productQty.length; i += 2) {
            items.add(new TransferDispatchRequest.Line(productQty[i], (int) productQty[i + 1]));
        }
        return new TransferDispatchRequest(items, "Anh Ba", null, null);
    }

    @Test
    @DisplayName("Extra N: order already dispatched -> returned unchanged")
    void alreadyDispatchedReturnedUnchanged() {
        order.dispatch(11L, "Anh Ba", null, NOW);

        TransferOrderDetailResponse result = service.dispatch(sourceBm, 1, body(P1, 5));

        assertThat(result.status()).isEqualTo(TransferOrderStatus.IN_TRANSIT);
        verify(posting, never()).moveAll(any());
        verify(auditLog, never()).save(any());
    }

    @Test
    @DisplayName("Extra A: P1 on two lines -> MSG166")
    void duplicateProductLineRefused() {
        assertBusiness(() -> service.dispatch(sourceBm, 1, body(P1, 5, P1, 5)), HttpStatus.BAD_REQUEST, "MSG166");
        verify(posting, never()).moveAll(any());
        verify(auditLog, never()).save(any());
        assertThat(order.getStatus()).isNotEqualTo(TransferOrderStatus.IN_TRANSIT);
    }
}
