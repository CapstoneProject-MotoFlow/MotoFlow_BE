-- Household business (HKD) tax, 06/12: the schema for items 1, 2a and 3 of the tax plan.

-- Item 1: a household business has one tax code for all its stores. It now lives in the configuration
-- (motoflow.household.tax-code, env HKD_TAX_CODE); a store keeps only its business location code, optional and
-- entered later. The old column held the household's tax code, not a location code, so it is cleared.
ALTER TABLE store RENAME COLUMN tax_code TO business_location_code;
UPDATE store SET business_location_code = NULL;

-- Item 3: two rates Owner sets with an effective date, like the discount threshold and the minimum margin: the VAT
-- rate and the provisional PIT rate on revenue. No row is seeded here, because set_by must name a user and a new
-- database has none yet; until Owner sets a rate the code uses its default (PricingRules).
-- V1 declared the two checks to replace without a name, so drop them by their content, as V7 does. Each needs two
-- strings: EXPIRY_WARNING alone also matches the expiry_warning_days check, and "rate IS NOT NULL" alone also matches
-- "markup_rate IS NOT NULL".
DO $$
DECLARE
    found record;
    dropped int := 0;
BEGIN
    FOR found IN
        SELECT conname FROM pg_constraint
        WHERE conrelid = 'pricing_policy'::regclass AND contype = 'c'
          AND ((pg_get_constraintdef(oid) LIKE '%RETAIL_PRICE%' AND pg_get_constraintdef(oid) LIKE '%EXPIRY_WARNING%')
            OR (pg_get_constraintdef(oid) LIKE '%MINIMUM_MARGIN%' AND pg_get_constraintdef(oid) LIKE '%rate IS NOT NULL%'))
    LOOP
        EXECUTE format('ALTER TABLE pricing_policy DROP CONSTRAINT %I', found.conname);
        dropped := dropped + 1;
    END LOOP;
    IF dropped <> 2 THEN
        RAISE EXCEPTION 'expected 2 pricing_policy checks to replace, found %', dropped;
    END IF;
END $$;
-- Named so that a later migration can drop them by name.
ALTER TABLE pricing_policy ADD CONSTRAINT pricing_policy_policy_type_check
    CHECK (policy_type IN ('RETAIL_PRICE', 'MARKUP_RATE', 'DISCOUNT_THRESHOLD', 'MINIMUM_MARGIN', 'EXPIRY_WARNING',
                           'HKD_VAT_RATE', 'HKD_PIT_PREPAY_RATE'));
ALTER TABLE pricing_policy ADD CONSTRAINT ck_pricing_policy_rate_required
    CHECK (policy_type NOT IN ('DISCOUNT_THRESHOLD', 'MINIMUM_MARGIN', 'HKD_VAT_RATE', 'HKD_PIT_PREPAY_RATE')
           OR rate IS NOT NULL);
-- The V1 checks "rate between 0 and 100" and "only a retail price or a markup names a product or category" already
-- hold for the two new types.

-- Item 2a: the number of the MISA invoice issued for a completed order, who entered it and when (all three or none),
-- and the VAT rate and amount fixed when the order completes (both or none). The code that writes these columns comes
-- in the next PR; until then they stay NULL on new orders.
ALTER TABLE sales_order
    ADD COLUMN invoice_number      VARCHAR(20),
    ADD COLUMN invoice_recorded_by BIGINT REFERENCES user_account(id),
    ADD COLUMN invoice_recorded_at TIMESTAMP,
    ADD COLUMN vat_rate            NUMERIC(5,2) CHECK (vat_rate >= 0 AND vat_rate <= 100),
    ADD COLUMN vat_amount          BIGINT CHECK (vat_amount >= 0),
    ADD CONSTRAINT ck_sales_order_invoice_recorded
        CHECK (num_nonnulls(invoice_number, invoice_recorded_by, invoice_recorded_at) IN (0, 3)),
    ADD CONSTRAINT ck_sales_order_vat_pair CHECK ((vat_rate IS NULL) = (vat_amount IS NULL));
-- A number is not unique: each cash register starts again at 1 every year. The same number twice in one store and
-- one year only gets a warning, so this index only speeds up that lookup.
CREATE INDEX idx_sales_order_invoice ON sales_order (store_id, invoice_number) WHERE invoice_number IS NOT NULL;

-- Orders completed before these columns existed: the standard rate of 1%, since pricing_policy has no VAT version
-- yet. BR-37 total (delivered quantity x actual unit price), computed in numeric and rounded half up like the code;
-- bigint / 100 would drop the fraction instead. No CHECK makes a completed order carry a VAT amount: many tests insert
-- completed orders directly.
UPDATE sales_order o
   SET vat_rate = 1.00,
       vat_amount = round(coalesce((SELECT sum(CAST(coalesce(l.delivered_qty, 0) AS BIGINT) * l.actual_unit_price)
                                      FROM sales_order_line l WHERE l.sales_order_id = o.id), 0) * 1.00 / 100)
 WHERE o.status = 'COMPLETED';
