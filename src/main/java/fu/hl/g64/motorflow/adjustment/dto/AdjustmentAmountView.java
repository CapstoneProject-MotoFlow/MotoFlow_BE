package fu.hl.g64.motorflow.adjustment.dto;

/**
 * One amount change of a request (UC-84 step 2): a payment's amount or what a receivable still asks for.
 *
 * @param before amount before posting; null for applied legacy lines with no snapshot
 * @param after  posted (or projected) amount; null for applied legacy lines with no snapshot
 */
public record AdjustmentAmountView(Long paymentId, Long receivableId, String label, Long before, long amountChange,
                                   Long after) {
}
