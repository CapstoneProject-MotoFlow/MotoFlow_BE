package fu.hl.g64.motorflow.adjustment;

import fu.hl.g64.motorflow.adjustment.dto.CorrectionRequest;
import fu.hl.g64.motorflow.adjustment.dto.CorrectionRequest.CorrectedDocument;
import fu.hl.g64.motorflow.adjustment.helper.DocumentCorrections;
import fu.hl.g64.motorflow.receivable.repository.PaymentRepository;
import fu.hl.g64.motorflow.receivable.repository.ReceivableRepository;
import fu.hl.g64.motorflow.receiving.repository.GoodsReceiptNoteRepository;
import fu.hl.g64.motorflow.sales.repository.SalesOrderRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/** UC-81 step 4 / Y-02: the corrected document's row is locked by its own repository, before the checks. */
@ExtendWith(MockitoExtension.class)
class DocumentCorrectionsLockTest {

    @Mock
    private SalesOrderRepository salesOrders;
    @Mock
    private GoodsReceiptNoteRepository receipts;
    @Mock
    private ReceivableRepository receivables;
    @Mock
    private PaymentRepository payments;

    /** The repositories not mocked here are passed as null: lockSource does not use them. */
    @InjectMocks
    private DocumentCorrections corrections;

    @Test
    void aSalesOrderIsLockedById() {
        corrections.lockSource(request(CorrectedDocument.SALES_ORDER, 7L));

        verify(salesOrders).findByIdForUpdate(7L);
        verifyNoMoreInteractions(salesOrders, receipts, receivables, payments);
    }

    @Test
    void aReceiptIsLockedById() {
        corrections.lockSource(request(CorrectedDocument.GOODS_RECEIPT_NOTE, 8L));

        verify(receipts).findByIdForUpdate(8L);
        verifyNoMoreInteractions(salesOrders, receipts, receivables, payments);
    }

    @Test
    void anOpeningDebtIsLockedById() {
        corrections.lockSource(request(CorrectedDocument.OPENING_RECEIVABLE, 9L));

        verify(receivables).findAllByIdForUpdate(List.of(9L));
        verifyNoMoreInteractions(salesOrders, receipts, receivables, payments);
    }

    @Test
    void aDebtPaymentIsLockedById() {
        corrections.lockSource(request(CorrectedDocument.DEBT_PAYMENT, 10L));

        verify(payments).findByIdForUpdate(10L);
        verifyNoMoreInteractions(salesOrders, receipts, receivables, payments);
    }

    private static CorrectionRequest request(CorrectedDocument type, long documentId) {
        return new CorrectionRequest(type, documentId, null, null, "Sửa số liệu", null);
    }
}
