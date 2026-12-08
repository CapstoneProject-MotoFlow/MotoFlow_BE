package fu.hl.g64.motorflow.sales.dto;

import fu.hl.g64.motorflow.operation.dto.AttachmentUpload;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

/**
 * PM 21/11: a deposit, first or additional, on a waiting order of a customer with a profile, in cash, by bank transfer
 * or both (góp ý UI 21/11). {@code cashAmount} and {@code transferAmount} may each be 0 or left out, but not both
 * (MSG333); a bank transfer needs its {@code transactionReference} (MSG154). Each part is saved as a verified deposit
 * and counts at once; {@code evidence} goes with the last part saved. {@code depositExpiresOn} is required with the
 * first deposit and must be after today; later deposits leave it out (the Branch Manager changes it with PATCH
 * deposit-expiry). {@code expectedDepositRecorded} is {@code deposit.total + deposit.unverified} as the seller saw it:
 * if it changed meanwhile, for instance because the same deposit was already sent, nothing is recorded (MSG194).
 */
public record DepositSplitRequest(
        @PositiveOrZero @Max(100_000_000_000L) Long cashAmount,
        @PositiveOrZero @Max(100_000_000_000L) Long transferAmount,
        @Size(max = 100) String transactionReference,
        LocalDate depositExpiresOn,
        @NotNull @PositiveOrZero Long expectedDepositRecorded,
        @Size(max = 10) List<@NotNull @Valid AttachmentUpload> evidence) {
}
