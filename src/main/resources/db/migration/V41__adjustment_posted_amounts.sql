-- Historical balances cannot be reconstructed from today's ledger. Leave legacy rows unknown.
ALTER TABLE adjustment_amount_line
    ADD COLUMN posted_before_amount bigint,
    ADD COLUMN posted_after_amount bigint,
    ADD CONSTRAINT ck_adjustment_amount_posted_pair CHECK (
        (posted_before_amount IS NULL AND posted_after_amount IS NULL) OR
        (posted_before_amount IS NOT NULL AND posted_after_amount IS NOT NULL
         AND posted_before_amount >= 0 AND posted_after_amount >= 0
         AND posted_after_amount - posted_before_amount = amount_change)
    );
