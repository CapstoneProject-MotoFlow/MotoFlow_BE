package fu.hl.g64.motorflow.sales.repository;

import fu.hl.g64.motorflow.sales.entity.SalesInvoiceIssue;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface SalesInvoiceIssueRepository extends JpaRepository<SalesInvoiceIssue, Long> {

    Optional<SalesInvoiceIssue> findBySalesOrderId(long salesOrderId);

    boolean existsBySalesOrderId(long salesOrderId);

    /** The highest number issued under the symbol, 0 when none. */
    @Query("select coalesce(max(i.invoiceNumber), 0) from SalesInvoiceIssue i where i.invoiceSymbol = :symbol")
    int maxNumber(String symbol);

    /**
     * Holds the numbering of one store until the transaction ends, so two orders of the store issued at once get two
     * numbers. Two 32-bit keys: a key space apart from the single-key locks of the pricing settings.
     */
    @Query(value = "select 1 from pg_advisory_xact_lock(2, CAST(:storeId AS INTEGER))", nativeQuery = true)
    Integer lockStoreNumbering(long storeId);
}
