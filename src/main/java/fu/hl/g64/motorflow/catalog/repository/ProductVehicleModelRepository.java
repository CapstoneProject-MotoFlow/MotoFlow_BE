package fu.hl.g64.motorflow.catalog.repository;

import fu.hl.g64.motorflow.catalog.entity.ProductVehicleModel;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

public interface ProductVehicleModelRepository extends JpaRepository<ProductVehicleModel, Long> {

    List<ProductVehicleModel> findByProductIdIn(Collection<Long> productIds);

    /**
     * The distinct parts linked to each of these vehicle models. Damaged-goods variants count too, since they copy the
     * links of their part (the category count leaves them out).
     */
    @Query("select x.vehicleModelId as vehicleModelId, count(distinct x.productId) as total "
            + "from ProductVehicleModel x where x.vehicleModelId in :vehicleModelIds group by x.vehicleModelId")
    List<ModelProductCount> countProductsByModelIn(Collection<Long> vehicleModelIds);

    interface ModelProductCount {
        Long getVehicleModelId();

        Long getTotal();
    }

    /** Runs at once, so new rows saved after it never clash with the unique keys of the old ones. */
    @Modifying
    @Query("delete from ProductVehicleModel x where x.productId = :productId")
    void deleteByProductId(Long productId);
}
