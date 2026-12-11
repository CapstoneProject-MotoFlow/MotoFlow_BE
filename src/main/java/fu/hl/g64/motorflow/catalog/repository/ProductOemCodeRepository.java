package fu.hl.g64.motorflow.catalog.repository;

import fu.hl.g64.motorflow.catalog.entity.ProductOemCode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface ProductOemCodeRepository extends JpaRepository<ProductOemCode, Long> {

    List<ProductOemCode> findByProductIdIn(Collection<Long> productIds);

    /** Runs at once, so new rows saved after it never clash with the unique keys of the old ones. */
    @Modifying
    @Query("delete from ProductOemCode x where x.productId = :productId")
    void deleteByProductId(Long productId);

    /**
     * Resolves matching product IDs via {@code ix_product_oem_code_trgm} up front so the outer product query
     * avoids an {@code OR ... IN (SubPlan)} that prevents PostgreSQL from merging GIN bitmap scans.
     */
    @Query(nativeQuery = true, value = """
            select distinct product_id
            from product_oem_code
            where search_fold(oem_code) like :like escape '\\'
            limit :limit
            """)
    List<Long> findProductIdsMatchingOemCode(@Param("like") String like, @Param("limit") int limit);
}
