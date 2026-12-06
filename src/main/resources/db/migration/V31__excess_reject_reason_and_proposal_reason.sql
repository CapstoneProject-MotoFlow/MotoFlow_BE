-- 05/12 review round 2: reasons R3 asks for that had nowhere to go.
-- UC-45 step 3: the reason Owner gives for rejecting the excess of a supplier receipt line.
ALTER TABLE goods_receipt_note_line ADD COLUMN excess_reject_reason VARCHAR(255);
-- R3 5.3.3 (Request Owner Approval): the reason a Branch Manager gives with a direction sent to the Owner.
ALTER TABLE discrepancy_case ADD COLUMN proposal_reason VARCHAR(255);
