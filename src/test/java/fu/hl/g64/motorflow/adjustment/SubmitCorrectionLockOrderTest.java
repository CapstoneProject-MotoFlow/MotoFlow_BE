package fu.hl.g64.motorflow.adjustment;

import fu.hl.g64.motorflow.adjustment.dto.CorrectionRequest;
import fu.hl.g64.motorflow.adjustment.dto.CorrectionRequest.CorrectedDocument;
import fu.hl.g64.motorflow.adjustment.helper.DocumentCorrections;
import fu.hl.g64.motorflow.adjustment.service.impl.AdjustmentServiceImpl;
import fu.hl.g64.motorflow.common.error.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.when;

/** UC-81 step 4 / Y-02: a correction locks its document before looking for another open correction of it. */
@ExtendWith(MockitoExtension.class)
class SubmitCorrectionLockOrderTest {

    @Mock
    private DocumentCorrections corrections;

    /** Only the corrections helper is reached before the plan refuses; the other dependencies are null. */
    @InjectMocks
    private AdjustmentServiceImpl adjustments;

    @Test
    void theDocumentIsLockedBeforeItIsChecked() {
        CorrectionRequest request = new CorrectionRequest(CorrectedDocument.SALES_ORDER, 7L, null, null,
                "Sửa số liệu", null);
        BusinessException open = new BusinessException(HttpStatus.CONFLICT, "MSG283", 12L);
        when(corrections.plan(null, request)).thenThrow(open);

        assertThatThrownBy(() -> adjustments.submitCorrection(null, request)).isSameAs(open);

        InOrder order = inOrder(corrections);
        order.verify(corrections).lockSource(request);
        order.verify(corrections).plan(null, request);
    }
}
