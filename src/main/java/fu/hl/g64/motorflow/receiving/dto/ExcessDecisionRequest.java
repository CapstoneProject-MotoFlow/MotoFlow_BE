package fu.hl.g64.motorflow.receiving.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * UC-45: Owner accepts or rejects the excess of every line of a confirmed GRN that still waits for a decision.
 * Review 05/12 (W-02): a rejection must carry the reason (R3 UC-45 step 3).
 */
public record ExcessDecisionRequest(
        @NotEmpty(message = "Vui lòng chọn nhận hoặc không nhận phần hàng thừa của từng dòng.")
        @Size(max = 500, message = "Tối đa 500 dòng.")
        List<@NotNull @Valid Line> lines) {

    public record Line(
            @NotNull(message = "Vui lòng chọn dòng của phiếu nhận hàng.")
            Long lineId,

            @NotNull(message = "Vui lòng chọn nhận hoặc không nhận phần hàng thừa.")
            Choice decision,

            // Review 05/12 (W-02): required when rejecting, ignored when accepting.
            @Size(max = 255, message = "Lý do tối đa 255 ký tự.")
            String reason) {

        /** Review 05/12 (W-02): the decision of the older callers that send no reason. */
        public Line(Long lineId, Choice decision) {
            this(lineId, decision, null);
        }

        @JsonIgnore
        @AssertTrue(message = "Vui lòng nhập lý do không nhận phần hàng thừa.")
        public boolean isReasonGivenForRejection() {
            return decision != Choice.REJECTED || (reason != null && !reason.isBlank());
        }
    }

    /** ACCEPTED adds the excess to the line's lot (BR-73); REJECTED puts it in awaiting return to supplier (BR-67). */
    public enum Choice {
        ACCEPTED,
        REJECTED
    }
}
