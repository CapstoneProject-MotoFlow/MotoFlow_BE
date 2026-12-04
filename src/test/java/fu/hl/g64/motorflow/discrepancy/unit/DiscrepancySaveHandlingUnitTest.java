package fu.hl.g64.motorflow.discrepancy.unit;

import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.discrepancy.dto.DiscrepancyCaseResponse;
import fu.hl.g64.motorflow.discrepancy.dto.DiscrepancyHandlingRequest;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DecisionStatus;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DecisionType;
import fu.hl.g64.motorflow.discrepancy.entity.enums.DiscrepancyCaseStatus;
import fu.hl.g64.motorflow.discrepancy.helper.DiscrepancySettlement.Progress;
import fu.hl.g64.motorflow.inventory.dto.LotQuantity;
import fu.hl.g64.motorflow.inventory.dto.MovePosting;
import fu.hl.g64.motorflow.inventory.entity.enums.MovementType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockStatus;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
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
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Report 5.1, sheet Discrepancy.saveHandling: DiscrepancyServiceImpl.saveHandling(handler, receiptId, request),
 * UTCID01-18.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class DiscrepancySaveHandlingUnitTest extends DiscrepancySheetUnitTestBase {

    private static DiscrepancyHandlingRequest.Line line(long caseId, DecisionType type, Integer wrong, Integer damaged,
                                                        Integer replacement) {
        return new DiscrepancyHandlingRequest.Line(caseId, wrong, damaged, null, replacement, type);
    }

    private static DiscrepancyHandlingRequest req(DiscrepancyHandlingRequest.Line... lines) {
        return new DiscrepancyHandlingRequest(List.of(lines), "NCC dong y");
    }

    private static DiscrepancyCaseResponse row(List<DiscrepancyCaseResponse> rows, long caseId) {
        return rows.stream().filter(r -> r.id() == caseId).findFirst().orElseThrow();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private List<MovePosting> moves() {
        ArgumentCaptor<List> cap = ArgumentCaptor.forClass(List.class);
        verify(posting, atLeast(0)).moveAll(cap.capture());
        return cap.getAllValues().stream().flatMap(b -> ((List<MovePosting>) b).stream()).toList();
    }

    private void assertRefused(AuthenticatedUser user, long receiptId, DiscrepancyHandlingRequest request,
                               HttpStatus status, String code) {
        assertBusiness(() -> service.saveHandling(user, receiptId, request), status, code);
        assertThat(moves()).isEmpty();
        verify(auditLog, never()).save(any());
    }

    @Test
    @DisplayName("UTCID01 N: BM decides RETURN_AND_REPLACE wrong 1, damaged 2 on case 1 -> DECIDED, replacement 3, RETURN_HOLD")
    void utcid01_bmDecidesStandardReturnAndReplace() {
        List<DiscrepancyCaseResponse> rows = service.saveHandling(manager2, 1L,
                req(line(1L, DecisionType.RETURN_AND_REPLACE, 1, 2, null)));

        DiscrepancyCaseResponse d1 = row(rows, 1L);
        assertThat(d1.decisionStatus()).isEqualTo(DecisionStatus.DECIDED);
        assertThat(d1.replacementRequiredQty()).isEqualTo(3);
        List<MovePosting> moved = moves();
        assertThat(moved).hasSize(2);
        assertThat(moved.get(0).fromStatus()).isEqualTo(StockStatus.WRONG_ITEM);
        assertThat(moved.get(0).toStatus()).isEqualTo(StockStatus.AWAITING_SUPPLIER_RETURN);
        assertThat(moved.get(0).lots()).containsExactly(new LotQuantity(6L, 1));
        assertThat(moved.get(1).fromStatus()).isEqualTo(StockStatus.DAMAGED);
        assertThat(moved.get(1).toStatus()).isEqualTo(StockStatus.AWAITING_SUPPLIER_RETURN);
        assertThat(moved.get(1).lots()).containsExactly(new LotQuantity(6L, 2));
        assertThat(savedLogs).singleElement().satisfies(l ->
                assertThat(l.getAction()).isEqualTo("DISCREPANCY_HANDLING_SAVED"));
    }

    @Test
    @DisplayName("UTCID02 N: BM proposes non-standard replacement 1 on case 1 -> AWAITING_OWNER, no stock moved, Owner notified")
    void utcid02_bmNonStandardReplacementBecomesProposal() {
        DiscrepancyCaseResponse d1 = row(service.saveHandling(manager2, 1L,
                req(line(1L, DecisionType.RETURN_AND_REPLACE, 1, 2, 1))), 1L);

        assertThat(d1.decisionStatus()).isEqualTo(DecisionStatus.AWAITING_OWNER);
        assertThat(moves()).isEmpty();
        verify(notifications).notifyOwners(eq("DISCREPANCY_DECISION_REQUESTED"), anyString(),
                eq("GOODS_RECEIPT_NOTE"), eq(1L));
        assertThat(savedLogs).singleElement().satisfies(l ->
                assertThat(l.getAction()).isEqualTo("DISCREPANCY_DECISION_PROPOSED"));
    }

    @Test
    @DisplayName("UTCID03 N: Owner decides RETURN_AND_REPLACE with replacement 1 -> DECIDED, stock moved")
    void utcid03_ownerDecidesPartialReplacementDirectly() {
        DiscrepancyCaseResponse d1 = row(service.saveHandling(owner, 1L,
                req(line(1L, DecisionType.RETURN_AND_REPLACE, 1, 2, 1))), 1L);

        assertThat(d1.decisionStatus()).isEqualTo(DecisionStatus.DECIDED);
        assertThat(d1.replacementRequiredQty()).isEqualTo(1);
        assertThat(moves()).hasSize(2);
    }

    @Test
    @DisplayName("UTCID04 N: Owner decides RETURN_NO_REPLACEMENT wrong 1, damaged 2 -> DECIDED, replacement 0, stock moved")
    void utcid04_ownerDecidesReturnNoReplacement() {
        DiscrepancyCaseResponse d1 = row(service.saveHandling(owner, 1L,
                req(line(1L, DecisionType.RETURN_NO_REPLACEMENT, 1, 2, null))), 1L);

        assertThat(d1.decisionStatus()).isEqualTo(DecisionStatus.DECIDED);
        assertThat(d1.replacementRequiredQty()).isZero();
        assertThat(moves()).hasSize(2);
    }

    @Test
    @DisplayName("UTCID05 N: Owner decides ACCEPT_NO_REPLACEMENT on case 1 -> DECIDED, no stock moved")
    void utcid05_ownerDecidesAcceptNoReplacement() {
        DiscrepancyCaseResponse d1 = row(service.saveHandling(owner, 1L,
                req(line(1L, DecisionType.ACCEPT_NO_REPLACEMENT, null, null, null))), 1L);

        assertThat(d1.decisionStatus()).isEqualTo(DecisionStatus.DECIDED);
        assertThat(moves()).isEmpty();
    }

    @Test
    @DisplayName("UTCID06 N: BM decides RETURN_AND_REPLACE for short case 2 replacement 2 -> DECIDED")
    void utcid06_bmDecidesShortageFullReplacement() {
        DiscrepancyCaseResponse d2 = row(service.saveHandling(manager2, 1L,
                req(line(2L, DecisionType.RETURN_AND_REPLACE, 0, 0, 2))), 2L);

        assertThat(d2.decisionStatus()).isEqualTo(DecisionStatus.DECIDED);
        assertThat(d2.replacementRequiredQty()).isEqualTo(2);
    }

    @Test
    @DisplayName("UTCID07 N: BM proposes RETURN_NO_REPLACEMENT for short case 2 -> AWAITING_OWNER, Owner notified")
    void utcid07_bmShortageWaiverProposalNotifiesOwner() {
        DiscrepancyCaseResponse d2 = row(service.saveHandling(manager2, 1L,
                req(line(2L, DecisionType.RETURN_NO_REPLACEMENT, 0, 0, null))), 2L);

        assertThat(d2.decisionStatus()).isEqualTo(DecisionStatus.AWAITING_OWNER);
        verify(notifications).notifyOwners(eq("DISCREPANCY_DECISION_REQUESTED"), anyString(),
                eq("GOODS_RECEIPT_NOTE"), eq(1L));
    }

    @Test
    @DisplayName("UTCID08 B: replacementRequiredQty 4 > limit 3 -> 400 MSG35")
    void utcid08_replacementExceedsLimitRefused() {
        assertRefused(manager2, 1L, req(line(1L, DecisionType.RETURN_AND_REPLACE, 1, 2, 4)),
                HttpStatus.BAD_REQUEST, "MSG35");
    }

    @Test
    @DisplayName("UTCID09 B: wrongReturnQty 2 > wrong 1 -> 400 MSG35")
    void utcid09_wrongReturnExceedsHeldRefused() {
        assertRefused(manager2, 1L, req(line(1L, DecisionType.RETURN_AND_REPLACE, 2, 2, null)),
                HttpStatus.BAD_REQUEST, "MSG35");
    }

    @Test
    @DisplayName("UTCID10 A: ACCEPT_NO_REPLACEMENT with damagedReturnQty 1 -> 400 MSG354")
    void utcid10_acceptWithReturnQtyRefused() {
        assertRefused(owner, 1L, req(line(1L, DecisionType.ACCEPT_NO_REPLACEMENT, null, 1, null)),
                HttpStatus.BAD_REQUEST, "MSG354");
    }

    @Test
    @DisplayName("UTCID11 A: RETURN_NO_REPLACEMENT with replacementRequiredQty 2 -> 400 MSG354")
    void utcid11_returnNoReplacementWithReplacementRefused() {
        assertRefused(owner, 1L, req(line(1L, DecisionType.RETURN_NO_REPLACEMENT, 1, 2, 2)),
                HttpStatus.BAD_REQUEST, "MSG354");
    }

    @Test
    @DisplayName("UTCID12 B: Short case 2 with replacementRequiredQty 1 < short 2 -> 400 MSG193")
    void utcid12_replacementBelowShortageRefused() {
        assertRefused(owner, 1L, req(line(2L, DecisionType.RETURN_AND_REPLACE, 0, 0, 1)),
                HttpStatus.BAD_REQUEST, "MSG193");
    }

    @Test
    @DisplayName("UTCID13 B: Case 1 has rejected excess 2, returnRequiredQty 1 < 2 -> 400 MSG134")
    void utcid13_returnBelowRejectedExcessRefused() {
        case1.addRejectedExcess(2);

        assertRefused(manager2, 1L,
                req(new DiscrepancyHandlingRequest.Line(1L, null, null, 1, null, DecisionType.RETURN_AND_REPLACE)),
                HttpStatus.BAD_REQUEST, "MSG134");
    }

    @Test
    @DisplayName("UTCID14 A: Case 1 already had 1 wrong item returned -> changing direction returns 409 MSG355")
    void utcid14_actedOnCaseCannotChangeDirection() {
        case1.agree(1, 2, 3);
        case1.decide(DecisionType.RETURN_AND_REPLACE, 21L, NOW.minusMinutes(20));
        progress.put(1L, new Progress(1, 0, 0, 0, 0, null, 0, 0, 0, 1, 0));

        assertRefused(owner, 1L, req(line(1L, DecisionType.ACCEPT_NO_REPLACEMENT, null, null, null)),
                HttpStatus.CONFLICT, "MSG355");
    }

    @Test
    @DisplayName("UTCID15 A: Unknown caseId 999 -> 400 MSG136")
    void utcid15_unknownCaseIdRefused() {
        assertRefused(manager2, 1L, req(line(999L, DecisionType.RETURN_AND_REPLACE, 1, 2, null)),
                HttpStatus.BAD_REQUEST, "MSG136");
    }

    @Test
    @DisplayName("UTCID16 A: Case 1 is CLOSED -> 409 MSG29")
    void utcid16_closedCaseRefused() {
        with(case1, "status", DiscrepancyCaseStatus.CLOSED);

        assertRefused(manager2, 1L, req(line(1L, DecisionType.RETURN_AND_REPLACE, 1, 2, null)),
                HttpStatus.CONFLICT, "MSG29");
    }

    @Test
    @DisplayName("UTCID17 A: BM 31 of store 3 saves handling for store 2 GRN -> 403 MSG05")
    void utcid17_otherStoreBmForbidden() {
        assertRefused(manager3, 1L, req(line(1L, DecisionType.RETURN_AND_REPLACE, 1, 2, null)),
                HttpStatus.FORBIDDEN, "MSG05");
    }

    @Test
    @DisplayName("UTCID18 A: Unknown receiptId 99999 -> 404 MSG132")
    void utcid18_unknownReceiptNotFound() {
        assertRefused(manager2, 99999L, req(line(1L, DecisionType.RETURN_AND_REPLACE, 1, 2, null)),
                HttpStatus.NOT_FOUND, "MSG132");
    }
}
