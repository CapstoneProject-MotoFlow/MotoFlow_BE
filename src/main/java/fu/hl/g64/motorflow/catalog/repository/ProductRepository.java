package fu.hl.g64.motorflow.catalog.repository;

import fu.hl.g64.motorflow.catalog.entity.Product;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ProductRepository extends JpaRepository<Product, Long>, JpaSpecificationExecutor<Product> {

    boolean existsBySku(String sku);

    /** GVHD 20/11 (PR 5): the damaged-goods ("hàng lỗi") variant of a part, if it has one. */
    Optional<Product> findByVariantOfProductId(Long productId);

    /** GVHD 20/11 (PR 5): the damaged-goods ("hàng lỗi") variants of these parts. */
    List<Product> findByVariantOfProductIdIn(Collection<Long> productIds);

    boolean existsByCategoryId(Long categoryId);

    /** The parts directly in each of these categories (not their sub-categories), damaged-goods variants left out. */
    @Query("select p.categoryId as categoryId, count(p) as total from Product p "
            + "where p.categoryId in :categoryIds and p.variantOfProductId is null group by p.categoryId")
    List<CategoryProductCount> countByCategoryIn(Collection<Long> categoryIds);

    interface CategoryProductCount {
        Long getCategoryId();

        Long getTotal();
    }

    /** Locks the part while its moving average is recalculated, so two receipts cannot overwrite each other. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id = :id")
    Optional<Product> findByIdForUpdate(Long id);

    /** Locks all listed parts in ascending id order so batch receipts never deadlock. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Product p where p.id in :ids order by p.id asc")
    List<Product> findAllByIdForUpdate(Collection<Long> ids);

    /**
     * Resolves matching product IDs via GIN trigram indexes up front so stock search avoids cross-table
     * {@code OR ... IN (SubPlan)} conditions that force sequential scans.
     */
    @Query(nativeQuery = true, value = """
            select id from (
                select p.id from product p
                where search_fold(p.sku) like :like escape '\\'
                   or search_fold(p.part_name) like :like escape '\\'
                union
                select oc.product_id as id from product_oem_code oc
                where search_fold(oc.oem_code) like :like escape '\\'
            ) matched
            limit :limit
            """)
    List<Long> findIdsMatchingSearchText(@Param("like") String like, @Param("limit") int limit);
}
