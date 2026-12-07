-- HKD item 2c: the invoices issued for completed sales orders through the e-invoice gateway, at the press of a button.
-- In this release the gateway is a simulator; item 2d adds MISA meInvoice. At most one invoice per order, and nothing
-- is saved when issuing fails, so there is no status, retry count or error here. The number issued is also written
-- into sales_order.invoice_number, as a typed number would be.
CREATE TABLE sales_invoice_issue (
    id BIGSERIAL PRIMARY KEY,
    sales_order_id BIGINT NOT NULL REFERENCES sales_order(id),
    store_id BIGINT NOT NULL REFERENCES store(id),
    provider VARCHAR(20) NOT NULL CONSTRAINT ck_sales_invoice_issue_provider CHECK (provider IN ('SIMULATOR')),
    invoice_symbol VARCHAR(20) NOT NULL,
    invoice_number INTEGER NOT NULL
        CONSTRAINT ck_sales_invoice_issue_number CHECK (invoice_number BETWEEN 1 AND 99999999),
    tax_authority_code VARCHAR(50) NOT NULL,
    lookup_code VARCHAR(50) NOT NULL,
    issued_by BIGINT NOT NULL REFERENCES user_account(id),
    issued_at TIMESTAMP NOT NULL,
    -- What the invoice says of the buyer, kept as issued; all null for "Bán cho người tiêu dùng".
    buyer_name VARCHAR(150),
    buyer_address VARCHAR(255),
    buyer_tax_code VARCHAR(20),
    -- The data sent to the gateway (seller, buyer, lines, total), from which the invoice is shown again.
    payload JSONB NOT NULL,
    CONSTRAINT uq_sales_invoice_issue_order UNIQUE (sales_order_id),
    CONSTRAINT uq_sales_invoice_issue_number UNIQUE (invoice_symbol, invoice_number)
);
