package fu.hl.g64.motorflow.stockcount.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * UC-93: counted quantities to save as a draft. {@code countedQty} null leaves the line uncounted; a line of another
 * count or a quantity below 0 is SC-8 (checked in the service, not here).
 */
public record StockCountLinesSaveRequest(
        @NotNull(message = "Vui lòng gửi danh sách dòng.")
        List<@NotNull @Valid Line> lines,
        Integer expectedCountingRound) {

    public record Line(
            @NotNull(message = "Vui lòng chọn dòng.")
            Long lineId,

            Integer countedQty,

            @Min(value = 0, message = "Số hàng hỏng không được âm.")
            Integer damagedQty,

            @Valid Expected expected) {
        public Line(Long lineId, Integer countedQty, Integer damagedQty) {
            this(lineId, countedQty, damagedQty, null);
        }
    }

    /** Optional for older clients. A null count is distinct from an explicit zero. */
    public record Expected(Integer countedQty, @NotNull Integer damagedQty, @NotNull Boolean recountRequested) {}
}
