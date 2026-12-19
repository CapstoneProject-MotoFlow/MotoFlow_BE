-- The balance at posting cannot be inferred reliably from today's stock for older requests.
ALTER TABLE adjustment_stock_line
    ADD COLUMN posted_after_qty integer CHECK (posted_after_qty >= 0);
