-- PM 09/12: recording the supplier's invoice is out of scope (BR-95 removed), so the columns of V33 go.
-- Dropping the columns also drops their CHECK constraints (ck_grn_supplier_invoice*, ck_grn_supplier_payment_method).
-- Invoices already recorded stay only in audit_log (SUPPLIER_INVOICE_SET).
ALTER TABLE goods_receipt_note
    DROP COLUMN supplier_invoice_number,
    DROP COLUMN supplier_invoice_date,
    DROP COLUMN supplier_invoice_amount_before_tax,
    DROP COLUMN supplier_invoice_vat_rate,
    DROP COLUMN supplier_invoice_vat_amount,
    DROP COLUMN supplier_invoice_total,
    DROP COLUMN supplier_payment_method;
