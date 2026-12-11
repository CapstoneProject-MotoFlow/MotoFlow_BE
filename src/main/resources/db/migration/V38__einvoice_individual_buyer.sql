-- E-invoice export for an individual buyer who gives their name (PM 11/12): exported on its own like COMPANY, the name
-- required; the personal identification number or personal tax code, address, phone and email optional; no contact
-- name, as the buyer is the person named. The type CHECK of V34 was declared on the column, so PostgreSQL named it:
-- found by its definition rather than by a guessed name.
DO $$
DECLARE
    name_of_check text;
BEGIN
    SELECT conname INTO name_of_check
    FROM pg_constraint
    WHERE conrelid = 'sales_order'::regclass AND contype = 'c'
      AND pg_get_constraintdef(oid) LIKE '%einvoice_buyer_type%''COMPANY''%''CONSUMER''%'
      AND pg_get_constraintdef(oid) NOT LIKE '%num_nonnulls%';
    IF name_of_check IS NULL THEN
        RAISE EXCEPTION 'CHECK on sales_order.einvoice_buyer_type not found';
    END IF;
    EXECUTE format('ALTER TABLE sales_order DROP CONSTRAINT %I', name_of_check);
END
$$;

ALTER TABLE sales_order
    ADD CONSTRAINT ck_sales_order_einvoice_buyer_type
        CHECK (einvoice_buyer_type IN ('COMPANY', 'CONSUMER', 'INDIVIDUAL')),
    ADD CONSTRAINT ck_sales_order_einvoice_individual CHECK (
        einvoice_buyer_type IS DISTINCT FROM 'INDIVIDUAL'
        OR (einvoice_buyer_name IS NOT NULL AND einvoice_buyer_contact IS NULL));
