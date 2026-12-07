-- HKD item 5: the supplier's invoice of a supplier delivery, recorded when it arrives (with the goods or later).
-- The household cannot deduct input VAT (Luật GTGT Điều 11.2), so the VAT is part of the purchase cost, already in the
-- unit price agreed on the PO; these columns only record the invoice for the accountant and change no cost.
-- vat_rate is empty for an invoice with several rates, or for a seller household's sales invoice without a rate.
ALTER TABLE goods_receipt_note
    ADD COLUMN supplier_invoice_number VARCHAR(20),
    ADD COLUMN supplier_invoice_date DATE,
    ADD COLUMN supplier_invoice_amount_before_tax BIGINT
        CONSTRAINT ck_grn_supplier_invoice_before_tax CHECK (supplier_invoice_amount_before_tax >= 0),
    ADD COLUMN supplier_invoice_vat_rate NUMERIC(4, 2)
        CONSTRAINT ck_grn_supplier_invoice_vat_rate CHECK (supplier_invoice_vat_rate IN (0, 5, 8, 10)),
    ADD COLUMN supplier_invoice_vat_amount BIGINT
        CONSTRAINT ck_grn_supplier_invoice_vat_amount CHECK (supplier_invoice_vat_amount >= 0),
    ADD COLUMN supplier_invoice_total BIGINT
        CONSTRAINT ck_grn_supplier_invoice_total CHECK (supplier_invoice_total > 0),
    ADD COLUMN supplier_payment_method VARCHAR(20)
        CONSTRAINT ck_grn_supplier_payment_method CHECK (supplier_payment_method IN ('CASH', 'BANK_TRANSFER')),
    -- Number, date, total and payment method come together; the breakdown only with a number.
    ADD CONSTRAINT ck_grn_supplier_invoice CHECK (
        num_nonnulls(supplier_invoice_number, supplier_invoice_date, supplier_invoice_total,
                     supplier_payment_method) IN (0, 4)
        AND (supplier_invoice_number IS NOT NULL
             OR num_nonnulls(supplier_invoice_amount_before_tax, supplier_invoice_vat_rate,
                             supplier_invoice_vat_amount) = 0)),
    -- Goods transferred between the household's stores have no invoice (NĐ 254 Điều 7.8.a).
    ADD CONSTRAINT ck_grn_supplier_invoice_type CHECK (
        supplier_invoice_number IS NULL OR receipt_type = 'SUPPLIER_DELIVERY');
