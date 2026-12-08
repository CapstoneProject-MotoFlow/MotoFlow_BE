-- E-invoice data export (plan HĐĐT v4, PM 08/12): MotoFlow no longer records the number of the invoice issued for an
-- order (V32, item 2a). The household's accountant issues the e-invoices on MISA meInvoice; MotoFlow exports the
-- data they need and records which orders have been exported.

DROP INDEX idx_sales_order_invoice;
ALTER TABLE sales_order
    DROP CONSTRAINT ck_sales_order_invoice_recorded,
    DROP COLUMN invoice_number,
    DROP COLUMN invoice_recorded_by,
    DROP COLUMN invoice_recorded_at;

-- A daily file of walk-in sales of one store: the completed orders of the days from date_from to date_to (at most
-- 31 days) not exported before.
CREATE TABLE einvoice_batch (
    id         BIGSERIAL PRIMARY KEY,
    store_id   BIGINT    NOT NULL REFERENCES store (id),
    date_from  DATE      NOT NULL,
    date_to    DATE      NOT NULL,
    created_by BIGINT    NOT NULL REFERENCES user_account (id),
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT ck_einvoice_batch_range CHECK (date_from <= date_to AND date_to - date_from <= 30)
);
CREATE INDEX idx_einvoice_batch_store ON einvoice_batch (store_id, date_from);

-- einvoice_buyer_type: COMPANY, the buyer asked for an invoice with their tax code and the order was exported on its
-- own; CONSUMER, the order went into a walk-in batch with no buyer details. Null until the order is first exported.
-- An order moved from a batch to COMPANY keeps its batch, so the batch file still shows where it went.
-- einvoice_exported_by/at are the latest export; einvoice_export_count counts the exports that changed something.
ALTER TABLE sales_order
    ADD COLUMN einvoice_buyer_type     VARCHAR(10) CHECK (einvoice_buyer_type IN ('COMPANY', 'CONSUMER')),
    ADD COLUMN einvoice_buyer_name     VARCHAR(400),
    ADD COLUMN einvoice_buyer_tax_code VARCHAR(14),
    ADD COLUMN einvoice_buyer_address  VARCHAR(500),
    ADD COLUMN einvoice_buyer_contact  VARCHAR(100),
    ADD COLUMN einvoice_buyer_phone    VARCHAR(20),
    ADD COLUMN einvoice_buyer_email    VARCHAR(100),
    ADD COLUMN einvoice_exported_by    BIGINT REFERENCES user_account (id),
    ADD COLUMN einvoice_exported_at    TIMESTAMP,
    ADD COLUMN einvoice_export_count   INT    NOT NULL DEFAULT 0 CHECK (einvoice_export_count >= 0),
    ADD COLUMN einvoice_batch_id       BIGINT REFERENCES einvoice_batch (id),
    ADD CONSTRAINT ck_sales_order_einvoice_exported CHECK (
        (einvoice_buyer_type IS NULL) = (einvoice_exported_by IS NULL)
        AND (einvoice_buyer_type IS NULL) = (einvoice_exported_at IS NULL)
        AND (einvoice_buyer_type IS NULL) = (einvoice_export_count = 0)),
    ADD CONSTRAINT ck_sales_order_einvoice_company CHECK (
        einvoice_buyer_type IS DISTINCT FROM 'COMPANY'
        OR num_nonnulls(einvoice_buyer_name, einvoice_buyer_tax_code, einvoice_buyer_address) = 3),
    ADD CONSTRAINT ck_sales_order_einvoice_consumer CHECK (
        einvoice_buyer_type IS DISTINCT FROM 'CONSUMER'
        OR (einvoice_batch_id IS NOT NULL
            AND num_nonnulls(einvoice_buyer_name, einvoice_buyer_tax_code, einvoice_buyer_address,
                             einvoice_buyer_contact, einvoice_buyer_phone, einvoice_buyer_email) = 0)),
    ADD CONSTRAINT ck_sales_order_einvoice_unexported CHECK (
        einvoice_buyer_type IS NOT NULL
        OR num_nonnulls(einvoice_buyer_name, einvoice_buyer_tax_code, einvoice_buyer_address,
                        einvoice_buyer_contact, einvoice_buyer_phone, einvoice_buyer_email, einvoice_batch_id) = 0);
CREATE INDEX idx_sales_order_einvoice_batch ON sales_order (einvoice_batch_id) WHERE einvoice_batch_id IS NOT NULL;
