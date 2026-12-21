-- A decision to wait for a wrong SKU still requires source confirmation.
ALTER TABLE transfer_order_line
    ADD COLUMN late_awaiting_redispatch_qty INTEGER NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_transfer_late_awaiting_redispatch
        CHECK (late_awaiting_redispatch_qty BETWEEN 0 AND awaiting_redispatch_qty);

-- Existing decisions did not identify the kind of shortage. Allocate them to
-- ordinary missing units and confirmed redispatches first, as on new orders.
WITH decisions AS (
    SELECT c.transfer_order_id, c.product_id,
           SUM(e.quantity) FILTER (WHERE e.resolution_type = 'LATE_DELIVERY_RECEIVED'
                                     AND e.confirmed_at IS NULL) AS pending,
           SUM(e.quantity) FILTER (WHERE e.resolution_type = 'NO_REPLACEMENT') AS waived
    FROM discrepancy_case c
    JOIN discrepancy_resolution_event e ON e.discrepancy_case_id = c.id
    JOIN transfer_order o ON o.id = c.transfer_order_id AND o.status = 'RECONCILING'
    GROUP BY c.transfer_order_id, c.product_id
), received AS (
    SELECT g.transfer_order_id, l.product_id, SUM(l.passed_qty + l.damaged_qty - l.excess_qty) AS qty
    FROM goods_receipt_note g
    JOIN goods_receipt_note_line l ON l.goods_receipt_note_id = g.id
    WHERE g.receipt_type = 'TRANSFER_IN' AND g.status = 'CONFIRMED'
    GROUP BY g.transfer_order_id, l.product_id
)
UPDATE transfer_order_line t
SET late_awaiting_redispatch_qty = LEAST(t.awaiting_redispatch_qty,
    GREATEST(0, d.pending - GREATEST(t.redispatch_in_transit_qty,
        t.dispatched_qty - r.qty - COALESCE(d.waived, 0) - t.awaiting_redispatch_qty)))
FROM decisions d JOIN received r USING (transfer_order_id, product_id)
WHERE t.transfer_order_id = d.transfer_order_id AND t.product_id = d.product_id
  AND t.awaiting_redispatch_qty > 0 AND d.pending > 0;
