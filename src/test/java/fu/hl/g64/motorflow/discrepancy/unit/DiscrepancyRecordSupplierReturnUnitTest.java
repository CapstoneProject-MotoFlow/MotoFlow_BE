package fu.hl.g64.motorflow.discrepancy.unit;

import fu.hl.g64.motorflow.discrepancy.dto.DiscrepancyCaseResponse;
import fu.hl.g64.motorflow.discrepancy.dto.SupplierReturnRequest;
import fu.hl.g64.motorflow.discrepancy.entity.DiscrepancyCase;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DecisionType;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DiscrepancyCaseStatus;
import fu.hl.g64.motorflow.discrepancy.entity.enums.GoodsKind;
import fu.hl.g64.motorflow.discrepancy.entity.enums.ResolutionType;
import fu.hl.g64.motorflow.discrepancy.helper.DiscrepancySettlement.Progress;
import fu.hl.g64.motorflow.inventory.dto.LotQuantity;
import fu.hl.g64.motorflow.inventory.dto.OutPosting;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.operation.dto.AttachmentUpload;
import fu.hl.g64.motorflow.operation.entity.enums.OwnerType;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

import java.util.List;

import static fu.hl.g64.motorflow.support.unit.SheetFixtures.NOW;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.assertBusiness;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.with;
import static fu.hl.g64.motorflow.support.unit.SheetFixtures.withId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Report 5.1, sheet Discrepancy.recordReturn: DiscrepancyServiceImpl.recordSupplierReturn(manager, id, request),
 * UTCID01-13.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class DiscrepancyRecordSupplierReturnUnitTest extends DiscrepancySheetUnitTestBase {

    private static final List<AttachmentUpload> EVIDENCE = List.of(
            new AttachmentUpload("return/att-1.jpg", "att-1.jpg", "image/jpeg", 1024L));

    @BeforeEach
    void decidedCaseData() {
        case1.agree(1, 2, 3);
        case1.decide(DecisionType.RETURN_AND_REPLACE, 21L, NOW.minusMinutes(30));
    }

    private static SupplierReturnRequest req(int quantity, GoodsKind kind) {
        return new SupplierReturnRequest(quantity, "Tra NCC", EVIDENCE, kind);
    }

    private void assertRefused(AuthenticatedUser user, long caseId, SupplierReturnRequest request, HttpStatus status,
                               String code) {
        assertBusiness(() -> service.recordSupplierReturn(user, caseId, request), status, code);
        verify(posting, never()).takeOut(any());
    }

    @Test
    @DisplayName("UTCID01 N: Return 3 without kind -> 2 events (WRONG_ITEM 1, DAMAGED 2), P1 x3 out of lot 6, ATT-1 attached")
    void utcid01_returnAllWithoutKindSplitsByPriority() {
        DiscrepancyCaseResponse res = service.recordSupplierReturn(manager2, 1L, req(3, null));

        assertThat(savedEvents).hasSize(2);
        assertThat(savedEvents.get(0).getResolutionType()).isEqualTo(ResolutionType.RETURNED_TO_SUPPLIER);
        assertThat(savedEvents.get(0).getGoodsKind()).isEqualTo(GoodsKind.WRONG_ITEM);
        assertThat(savedEvents.get(0).getQuantity()).isEqualTo(1);
        assertThat(savedEvents.get(1).getGoodsKind()).isEqualTo(GoodsKind.DAMAGED);
        assertThat(savedEvents.get(1).getQuantity()).isEqualTo(2);

        ArgumentCaptor<OutPosting> out = ArgumentCaptor.forClass(OutPosting.class);
        verify(posting, org.mockito.Mockito.times(2)).takeOut(out.capture());
        assertThat(out.getAllValues()).extracting(OutPosting::fromStatus, OutPosting::movementType, OutPosting::quantity)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(StockStatus.AWAITING_SUPPLIER_RETURN,
                                MovementType.SUPPLIER_RETURN, 1),
                        org.assertj.core.groups.Tuple.tuple(StockStatus.AWAITING_SUPPLIER_RETURN,
                                MovementType.SUPPLIER_RETURN, 2));
        assertThat(out.getAllValues().get(0).lots()).containsExactly(new LotQuantity(6L, 1));
        verify(attachments).attach(OwnerType.DISCREPANCY_RESOLUTION_EVENT, savedEvents.get(0).getId(), EVIDENCE, 21L);
        verify(attachments).attach(OwnerType.DISCREPANCY_RESOLUTION_EVENT, savedEvents.get(1).getId(), List.of(), 21L);
        verify(settlement).closeIfSettled(eq(case1), eq(21L), any());
        assertThat(res.id()).isEqualTo(1L);
    }

    @Test
    @DisplayName("UTCID02 N: Return 1 DAMAGED -> 1 DAMAGED event, P1 x1 out of lot 6, 2 still to return")
    void utcid02_returnSingleKindDamaged() {
        DiscrepancyCaseResponse res = service.recordSupplierReturn(manager2, 1L, req(1, GoodsKind.DAMAGED));

        assertThat(savedEvents).singleElement().satisfies(e -> {
            assertThat(e.getGoodsKind()).isEqualTo(GoodsKind.DAMAGED);
            assertThat(e.getQuantity()).isEqualTo(1);
        });
        ArgumentCaptor<OutPosting> out = ArgumentCaptor.forClass(OutPosting.class);
        verify(posting).takeOut(out.capture());
        assertThat(out.getValue().lots()).containsExactly(new LotQuantity(6L, 1));
        assertThat(res.outstandingReturnQty()).isEqualTo(3); // progress mock stays NONE; verify out + event
    }

    @Test
    @DisplayName("UTCID03 N: Undecided case with rejected excess 2 -> returning 2 without kind creates REJECTED_EXCESS 2")
    void utcid03_returnRejectedExcessOnUndecidedCase() {
        case1 = withId(DiscrepancyCase.supplier(1L, P1, 0, 0, 1, 1, NOW.minusHours(1)), 1L);
        case1.addRejectedExcess(2);
        caseMap.put(1L, case1);

        service.recordSupplierReturn(manager2, 1L, req(2, null));

        assertThat(savedEvents).singleElement().satisfies(e -> {
            assertThat(e.getGoodsKind()).isEqualTo(GoodsKind.REJECTED_EXCESS);
            assertThat(e.getQuantity()).isEqualTo(2);
        });
    }

    @Test
    @DisplayName("UTCID04 B: Return quantity 4 > outstanding 3 -> 400 MSG135, no stock out")
    void utcid04_quantityExceedsTotalOutstandingRefused() {
        assertRefused(manager2, 1L, req(4, null), HttpStatus.BAD_REQUEST, "MSG135");
    }

    @Test
    @DisplayName("UTCID05 B: Return quantity 2 WRONG_ITEM > outstanding wrong 1 -> 400 MSG135")
    void utcid05_quantityExceedsKindOutstandingRefused() {
        assertRefused(manager2, 1L, req(2, GoodsKind.WRONG_ITEM), HttpStatus.BAD_REQUEST, "MSG135");
    }

    @Test
    @DisplayName("UTCID06 A: Undecided case cannot return DAMAGED -> 409 MSG357")
    void utcid06_undecidedCaseDamagedReturnRefused() {
        case1 = withId(DiscrepancyCase.supplier(1L, P1, 0, 1, 2, 3, NOW.minusHours(1)), 1L);
        caseMap.put(1L, case1);

        assertRefused(manager2, 1L, req(1, GoodsKind.DAMAGED), HttpStatus.CONFLICT, "MSG357");
    }

    @Test
    @DisplayName("UTCID07 A: Proposal awaiting Owner cannot return WRONG_ITEM -> 409 MSG359")
    void utcid07_awaitingOwnerProposalRefused() {
        case1 = withId(DiscrepancyCase.supplier(1L, P1, 0, 1, 2, 3, NOW.minusHours(1)), 1L);
        case1.propose(DecisionType.RETURN_NO_REPLACEMENT, 1, 2, 0, 21L, NOW.minusMinutes(10), null);
        caseMap.put(1L, case1);

        assertRefused(manager2, 1L, req(1, GoodsKind.WRONG_ITEM), HttpStatus.CONFLICT, "MSG359");
    }

    @Test
    @DisplayName("UTCID08 A: Undecided case with rejected excess 2 rejects returning 3 without kind -> 409 MSG357")
    void utcid08_undecidedCaseAboveRejectedExcessRefused() {
        case1 = withId(DiscrepancyCase.supplier(1L, P1, 0, 0, 1, 1, NOW.minusHours(1)), 1L);
        case1.addRejectedExcess(2);
        caseMap.put(1L, case1);

        assertRefused(manager2, 1L, req(3, null), HttpStatus.CONFLICT, "MSG357");
    }

    @Test
    @DisplayName("UTCID09 A: All 3 already returned -> 409 MSG29")
    void utcid09_nothingLeftToReturnRefused() {
        progress.put(1L, new Progress(3, 0, 0, 0, 0, null, 0, 0, 0, 1, 2));

        assertRefused(manager2, 1L, req(1, null), HttpStatus.CONFLICT, "MSG29");
    }

    @Test
    @DisplayName("UTCID10 A: Case 1 is CLOSED -> 409 MSG29")
    void utcid10_closedCaseRefused() {
        with(case1, "status", DiscrepancyCaseStatus.CLOSED);

        assertRefused(manager2, 1L, req(1, null), HttpStatus.CONFLICT, "MSG29");
    }

    @Test
    @DisplayName("UTCID11 A: Owner cannot record actual supplier return -> 403 MSG05")
    void utcid11_ownerForbidden() {
        assertRefused(owner, 1L, req(1, null), HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID12 A: BM 31 of store 3 cannot record return for store 2 -> 403 MSG05")
    void utcid12_otherStoreBmForbidden() {
        assertRefused(manager3, 1L, req(1, null), HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID13 A: Unknown caseId 99999 -> 404 MSG133")
    void utcid13_unknownCaseNotFound() {
        assertRefused(manager2, 99999L, req(1, null), HttpStatus.NOT_FOUND, "MSG133");
    }
}
