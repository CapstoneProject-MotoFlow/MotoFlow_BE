-- Round zero is the initial count. A recount invalidates drafts even when the same lines are reset.
ALTER TABLE stock_count
    ADD COLUMN counting_round integer NOT NULL DEFAULT 0 CHECK (counting_round >= 0);

-- Existing recounts also need a nonzero token so pre-upgrade drafts cannot submit into them.
UPDATE stock_count c
SET counting_round = 1
WHERE c.status = 'COUNTING'
  AND EXISTS (SELECT 1 FROM stock_count_line l WHERE l.stock_count_id = c.id AND l.recount_requested);
