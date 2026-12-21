-- The initial dispatch already moved the ordered lots to IN_TRANSIT. Only the
-- source can release a substituted quantity for receipt, without another move.
ALTER TABLE transfer_order_line
    ADD COLUMN awaiting_redispatch_qty INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN redispatch_in_transit_qty INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN redispatched_qty BIGINT NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_transfer_redispatch_qty CHECK (
        awaiting_redispatch_qty BETWEEN 0 AND COALESCE(dispatched_qty, 0)
        AND redispatch_in_transit_qty BETWEEN 0 AND COALESCE(dispatched_qty, 0) - awaiting_redispatch_qty
        AND redispatched_qty >= redispatch_in_transit_qty);

ALTER TABLE discrepancy_resolution_event DROP CONSTRAINT discrepancy_resolution_event_resolution_type_check;
ALTER TABLE discrepancy_resolution_event ADD CONSTRAINT discrepancy_resolution_event_resolution_type_check
    CHECK (resolution_type IN ('MOVED_TO_AWAITING_RETURN', 'RELEASED_FROM_AWAITING_RETURN', 'RETURNED_TO_SUPPLIER',
                               'REPLACEMENT_RECEIVED', 'LATE_DELIVERY_RECEIVED', 'RECEIVED_BACK_AT_SOURCE',
                               'APPROVED_LOSS', 'CLOSED_BY_AGREEMENT', 'ACCEPTED_AS_VARIANT',
                               'RECEIVED_AS_OTHER_PRODUCT', 'NO_REPLACEMENT', 'RECEIVER_MISCOUNT',
                               'WRONG_ITEM_RETURNED', 'WRONG_ITEM_REDISPATCHED'));

-- Existing open orders: guard only missing ordered units. Wrong items delivered
-- on top of a full receipt never block a part. No inventory movements are replayed.
WITH counted AS (
    SELECT g.transfer_order_id, l.product_id,
           SUM(LEAST(l.wrong_item_qty, GREATEST(l.document_qty - l.passed_qty - l.damaged_qty, 0))) AS substituted,
           SUM(l.passed_qty + l.damaged_qty - l.excess_qty) AS arrived
    FROM goods_receipt_note g
    JOIN goods_receipt_note_line l ON l.goods_receipt_note_id = g.id
    JOIN transfer_order o ON o.id = g.transfer_order_id AND o.status = 'RECONCILING'
    WHERE g.receipt_type = 'TRANSFER_IN' AND g.status = 'CONFIRMED'
    GROUP BY g.transfer_order_id, l.product_id
), waived AS (
    SELECT c.transfer_order_id, c.product_id, SUM(e.quantity) AS qty
    FROM discrepancy_case c JOIN discrepancy_resolution_event e ON e.discrepancy_case_id = c.id
    WHERE e.resolution_type = 'NO_REPLACEMENT'
    GROUP BY c.transfer_order_id, c.product_id
)
UPDATE transfer_order_line t
SET awaiting_redispatch_qty = GREATEST(0, LEAST(r.substituted, t.dispatched_qty - r.arrived) - COALESCE(w.qty, 0))
FROM counted r LEFT JOIN waived w USING (transfer_order_id, product_id)
WHERE t.transfer_order_id = r.transfer_order_id AND t.product_id = r.product_id AND r.substituted > 0;
