-- E-invoice export for an individual buyer who gives their name (PM 11/12): exported on its own like COMPANY, the
-- name required; personal ID or tax code, address, phone and email optional; no contact name (the name is the person).
-- V34 declared the buyer type check inline, so PostgreSQL named it; find it by its definition and replace it.
DO $$
DECLARE
    old_check text;
BEGIN
    SELECT conname INTO old_check
    FROM pg_constraint
    WHERE conrelid = 'sales_order'::regclass AND contype = 'c'
      AND pg_get_constraintdef(oid) LIKE '%einvoice_buyer_type%COMPANY%CONSUMER%'
      AND pg_get_constraintdef(oid) NOT LIKE '%num_nonnulls%'
      AND pg_get_constraintdef(oid) NOT LIKE '%IS NULL%';
    IF old_check IS NULL THEN
        RAISE EXCEPTION 'check constraint on sales_order.einvoice_buyer_type not found';
    END IF;
    EXECUTE format('ALTER TABLE sales_order DROP CONSTRAINT %I', old_check);
END
$$;

ALTER TABLE sales_order
    ADD CONSTRAINT ck_sales_order_einvoice_buyer_type
        CHECK (einvoice_buyer_type IN ('COMPANY', 'CONSUMER', 'INDIVIDUAL')),
    ADD CONSTRAINT ck_sales_order_einvoice_individual CHECK (
        einvoice_buyer_type IS DISTINCT FROM 'INDIVIDUAL'
        OR (einvoice_buyer_name IS NOT NULL AND einvoice_buyer_contact IS NULL));
