package fu.hl.g64.motorflow.sales.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * E-invoice export (PM 08/12): one walk-in file of a store, the completed orders of the days from {@code dateFrom} to
 * {@code dateTo} that had not been exported; each of them points here (sales_order.einvoice_batch_id).
 */
@Entity
@Table(name = "einvoice_batch")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class EInvoiceBatch {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "date_from", nullable = false)
    private LocalDate dateFrom;

    @Column(name = "date_to", nullable = false)
    private LocalDate dateTo;

    @Column(name = "created_by", nullable = false)
    private Long createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    public static EInvoiceBatch create(long storeId, LocalDate dateFrom, LocalDate dateTo, long createdBy,
                                       LocalDateTime now) {
        if (dateFrom.isAfter(dateTo)) {
            throw new IllegalArgumentException("batch from " + dateFrom + " to " + dateTo);
        }
        EInvoiceBatch batch = new EInvoiceBatch();
        batch.storeId = storeId;
        batch.dateFrom = dateFrom;
        batch.dateTo = dateTo;
        batch.createdBy = createdBy;
        batch.createdAt = now;
        return batch;
    }
}
