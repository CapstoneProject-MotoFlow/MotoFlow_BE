-- Speed up substring search_fold(...) LIKE '%...%' queries (TC-PERF-002, UC-13, UC-47) with GIN trigram indexes.
-- pg_trgm is a trusted extension in PostgreSQL 13+ (installable by the database owner without superuser).
CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- Rewrite search_fold from LANGUAGE sql to LANGUAGE plpgsql so PostgreSQL does not inline its body
-- during query planning; keeping the FuncExpr intact allows the planner to match the GIN expression indexes below.
CREATE OR REPLACE FUNCTION search_fold(value text) RETURNS text
    LANGUAGE plpgsql IMMUTABLE STRICT PARALLEL SAFE
    AS $$
BEGIN
    RETURN lower(translate(normalize(value, NFC),
        'àÀáÁạẠảẢãÃâÂầẦấẤậẬẩẨẫẪăĂằẰắẮặẶẳẲẵẴèÈéÉẹẸẻẺẽẼêÊềỀếẾệỆểỂễỄìÌíÍịỊỉỈĩĨòÒóÓọỌỏỎõÕôÔồỒốỐộỘổỔỗỖơƠờỜớỚợỢởỞỡỠùÙúÚụỤủỦũŨưƯừỪứỨựỰửỬữỮỳỲýÝỵỴỷỶỹỸđĐABCDEFGHIJKLMNOPQRSTUVWXYZ',
        'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaeeeeeeeeeeeeeeeeeeeeeeiiiiiiiiiioooooooooooooooooooooooooooooooooouuuuuuuuuuuuuuuuuuuuuuyyyyyyyyyyddabcdefghijklmnopqrstuvwxyz'));
END;
$$;

CREATE INDEX ix_product_sku_trgm
    ON product USING gin (search_fold(sku) gin_trgm_ops);

CREATE INDEX ix_product_part_name_trgm
    ON product USING gin (search_fold(part_name) gin_trgm_ops);

CREATE INDEX ix_product_oem_code_trgm
    ON product_oem_code USING gin (search_fold(oem_code) gin_trgm_ops);

CREATE INDEX ix_stock_balance_bin_trgm
    ON stock_balance USING gin (search_fold(bin_location) gin_trgm_ops)
    WHERE bin_location IS NOT NULL;

CREATE INDEX ix_customer_name_trgm
    ON customer USING gin (search_fold(customer_name) gin_trgm_ops);

CREATE INDEX ix_supplier_name_trgm
    ON supplier USING gin (search_fold(supplier_name) gin_trgm_ops);

CREATE INDEX ix_sales_order_customer_snapshot_trgm
    ON sales_order USING gin (search_fold(customer_name_snapshot) gin_trgm_ops)
    WHERE customer_name_snapshot IS NOT NULL;

CREATE INDEX ix_lot_manufacturer_lot_no_trgm
    ON lot USING gin (search_fold(manufacturer_lot_no) gin_trgm_ops)
    WHERE manufacturer_lot_no IS NOT NULL;
