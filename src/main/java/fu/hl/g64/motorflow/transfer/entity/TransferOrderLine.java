package fu.hl.g64.motorflow.transfer.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A part moved on a transfer order. */
@Entity
@Table(name = "transfer_order_line")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TransferOrderLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transfer_order_id", nullable = false)
    private Long transferOrderId;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(name = "planned_qty", nullable = false)
    private int plannedQty;

    @Column(name = "prepared_qty")
    private Integer preparedQty;

    @Column(name = "dispatched_qty")
    private Integer dispatchedQty;

    @Column(name = "extra_dispatched_qty", nullable = false)
    private int extraDispatchedQty;

    @Column(name = "makeup_for_case_id")
    private Long makeupForCaseId;

    @Column(name = "awaiting_redispatch_qty", nullable = false)
    private int awaitingRedispatchQty;

    @Column(name = "redispatch_in_transit_qty", nullable = false)
    private int redispatchInTransitQty;

    /** Cumulative, including repeated wrong deliveries. Also guards against replaying a partial confirmation. */
    @Column(name = "redispatched_qty", nullable = false)
    private long redispatchedQty;

    /** Pending late decisions for substituted units. They only become receivable when the source resends. */
    @Column(name = "late_awaiting_redispatch_qty", nullable = false)
    private int lateAwaitingRedispatchQty;

    public int undecidedSubstitutions() {
        return awaitingRedispatchQty - lateAwaitingRedispatchQty;
    }

    /** A late decision covers ordinary missing units first, then any remaining substituted units. */
    public void decideLate(int quantity, int undecided) {
        int ordinary = Math.max(0, undecided - undecidedSubstitutions());
        lateAwaitingRedispatchQty += Math.max(0, quantity - ordinary);
    }

    /** A wrong delivery on a subsequent receipt needs a fresh confirmation from the source. */
    public void recordArrival(int arrived, int substituted, int pendingLate) {
        if (arrived < 0 || substituted < 0 || dispatchedQty == null || substituted > dispatchedQty - awaitingRedispatchQty) {
            throw new IllegalArgumentException("invalid substituted quantity");
        }
        redispatchInTransitQty = Math.max(0, redispatchInTransitQty - arrived - substituted);
        // Do not let a failed late delivery release an unrelated undecided shortage of the same SKU.
        lateAwaitingRedispatchQty += Math.min(substituted, Math.max(0, pendingLate - lateAwaitingRedispatchQty - arrived));
        awaitingRedispatchQty += substituted;
    }

    /** Returns the number of newly dispatched units that still need a pending delivery event. */
    public int confirmRedispatch(int quantity) {
        if (quantity <= 0 || quantity > awaitingRedispatchQty) {
            throw new IllegalArgumentException("invalid redispatch quantity");
        }
        int alreadyPending = Math.min(quantity, lateAwaitingRedispatchQty);
        lateAwaitingRedispatchQty -= alreadyPending;
        awaitingRedispatchQty -= quantity;
        redispatchInTransitQty += quantity;
        redispatchedQty += quantity;
        return quantity - alreadyPending;
    }

    public void waiveRedispatch(int quantity) {
        awaitingRedispatchQty -= Math.min(undecidedSubstitutions(), quantity);
    }

    /** UC-71: {@code makeupForCaseId} is set on a make-up shipment (BR-62). */
    public static TransferOrderLine create(Long transferOrderId, Long productId, int plannedQty, Long makeupForCaseId) {
        TransferOrderLine line = new TransferOrderLine();
        line.transferOrderId = transferOrderId;
        line.productId = productId;
        line.plannedQty = plannedQty;
        line.makeupForCaseId = makeupForCaseId;
        return line;
    }

    /** UC-74: confirmed once and never changed afterwards (BR-58, BR-68). */
    public void recordDispatched(int quantity) {
        if (dispatchedQty != null) {
            throw new IllegalStateException("line " + id + " was already dispatched");
        }
        dispatchedQty = quantity;
    }

    /** UC-75: adds to what the source confirmed it sent above the dispatch; the dispatch itself never changes. */
    public void confirmExtraDispatch(int quantity) {
        if (quantity < 0) {
            throw new IllegalArgumentException("extra quantity must not be negative");
        }
        extraDispatchedQty += quantity;
    }

    /** UC-57: what the person preparing the dispatch actually took out; never more than planned. */
    public void recordPrepared(int preparedQty) {
        if (preparedQty < 0 || preparedQty > plannedQty) {
            throw new IllegalArgumentException("prepared quantity must be 0.." + plannedQty);
        }
        this.preparedQty = preparedQty;
    }
}
