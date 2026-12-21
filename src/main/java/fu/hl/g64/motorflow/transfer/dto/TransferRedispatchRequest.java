package fu.hl.g64.motorflow.transfer.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** The client echoes the cumulative amount it saw, so a retry cannot release a second batch. */
public record TransferRedispatchRequest(
        @NotNull @Min(1) Integer quantity,
        @NotNull @Min(0) Long expectedRedispatchedQty) {
}
