package fu.hl.g64.motorflow.common.text;

import fu.hl.g64.motorflow.catalog.repository.ProductOemCodeRepository;
import fu.hl.g64.motorflow.catalog.repository.ProductRepository;
import fu.hl.g64.motorflow.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SearchTrigramIndexTest extends IntegrationTest {

    @Autowired
    private ProductRepository products;

    @Autowired
    private ProductOemCodeRepository oemCodes;

    @Test
    void migrationInstallsPgTrgmAndAllSearchIndexes() {
        Integer extCount = jdbc.queryForObject(
                "SELECT count(*) FROM pg_extension WHERE extname = 'pg_trgm'", Integer.class);
        assertThat(extCount).isEqualTo(1);

        List<String> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND indexname LIKE 'ix_%_trgm'",
                String.class);
        assertThat(indexes).containsExactlyInAnyOrder(
                "ix_product_sku_trgm",
                "ix_product_part_name_trgm",
                "ix_product_oem_code_trgm",
                "ix_stock_balance_bin_trgm",
                "ix_customer_name_trgm",
                "ix_supplier_name_trgm",
                "ix_sales_order_customer_snapshot_trgm",
                "ix_lot_manufacturer_lot_no_trgm"
        );
    }

    @Test
    void productSearchUsesGinTrigramIndexAndMatchesSkuNameAndOemCode() {
        List<Long> cats = jdbc.queryForList(
                "SELECT id FROM part_category WHERE parent_id IS NOT NULL ORDER BY id LIMIT 1", Long.class);
        Long catId = cats.isEmpty() ? null : cats.getFirst();
        boolean createdCat = false;
        if (catId == null) {
            catId = jdbc.queryForObject(
                    "INSERT INTO part_category (category_name, vehicle_type) VALUES ('Trigram Cat', 'MOTORCYCLE') RETURNING id",
                    Long.class);
            createdCat = true;
        }
        List<Long> userIds = jdbc.queryForList("SELECT id FROM user_account ORDER BY id LIMIT 1", Long.class);
        Long userId = userIds.isEmpty() ? null : userIds.getFirst();
        boolean createdUser = false;
        if (userId == null) {
            userId = jdbc.queryForObject("""
                    INSERT INTO user_account (username, password_hash, full_name, phone, role)
                    VALUES ('trigram_test_user', 'x', 'Trigram Test', '0999999999', 'OWNER')
                    RETURNING id
                    """, Long.class);
            createdUser = true;
        }

        try {
            jdbc.update("""
                    INSERT INTO product (sku, part_name, category_id, brand, base_unit, initial_unit_cost, status, created_by)
                    SELECT 'TRGM-SKU-' || lpad(g::text, 5, '0'),
                           'Phụ tùng Trigram ' || lpad(g::text, 5, '0'),
                           ?, 'Honda', 'Cái', 100000, 'ACTIVE', ?
                    FROM generate_series(1, 3000) g
                    """, catId, userId);

            Long targetId = jdbc.queryForObject(
                    "SELECT id FROM product WHERE sku = 'TRGM-SKU-01234'", Long.class);
            jdbc.update(
                    "INSERT INTO product_oem_code (product_id, oem_code) VALUES (?, 'OEM-TRGM-9988')",
                    targetId);

            jdbc.execute("ANALYZE product");
            jdbc.execute("ANALYZE product_oem_code");

            List<String> plan = jdbc.queryForList("""
                    EXPLAIN
                    SELECT id FROM product
                    WHERE search_fold(sku) LIKE '%trgm-sku-01234%' ESCAPE '\\'
                       OR search_fold(part_name) LIKE '%trgm-sku-01234%' ESCAPE '\\'
                    """, String.class);
            String planText = String.join("\n", plan);
            assertThat(planText).contains("Bitmap Index Scan");
            assertThat(planText).doesNotContain("Seq Scan on product");

            assertThat(products.findIdsMatchingSearchText(SearchText.likePattern("01234"), 501))
                    .containsExactly(targetId);
            assertThat(products.findIdsMatchingSearchText(SearchText.likePattern("phu tung trigram 01234"), 501))
                    .containsExactly(targetId);
            assertThat(products.findIdsMatchingSearchText(SearchText.likePattern("9988"), 501))
                    .containsExactly(targetId);
            assertThat(oemCodes.findProductIdsMatchingOemCode(SearchText.likePattern("oem-trgm-9988"), 501))
                    .containsExactly(targetId);
        } finally {
            jdbc.update("DELETE FROM product_oem_code WHERE oem_code = 'OEM-TRGM-9988'");
            jdbc.update("DELETE FROM product WHERE sku LIKE 'TRGM-SKU-%'");
            if (createdCat) {
                jdbc.update("DELETE FROM part_category WHERE id = ?", catId);
            }
            if (createdUser) {
                jdbc.update("DELETE FROM user_account WHERE id = ?", userId);
            }
        }
    }
}
