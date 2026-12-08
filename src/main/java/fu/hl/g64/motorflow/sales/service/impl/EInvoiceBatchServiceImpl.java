package fu.hl.g64.motorflow.sales.service.impl;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.common.config.HouseholdProperties;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.sales.dto.EInvoiceBatchData;
import fu.hl.g64.motorflow.sales.dto.EInvoiceBatchRequest;
import fu.hl.g64.motorflow.sales.entity.EInvoiceBatch;
import fu.hl.g64.motorflow.sales.helper.OrderEInvoices;
import fu.hl.g64.motorflow.sales.helper.SalesOrderHistory;
import fu.hl.g64.motorflow.sales.repository.EInvoiceBatchRepository;
import fu.hl.g64.motorflow.sales.repository.EInvoiceQueries;
import fu.hl.g64.motorflow.sales.service.EInvoiceBatchService;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class EInvoiceBatchServiceImpl implements EInvoiceBatchService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final EInvoiceBatchRepository batches;
    private final EInvoiceQueries queries;
    private final OrderEInvoices einvoices;
    private final StoreRepository stores;
    private final HouseholdProperties household;
    private final Clock clock;

    /**
     * Puts the store's completed orders of those days not exported yet into a new batch. They are locked before they
     * are checked ({@link EInvoiceQueries#batch}), so two sellers pressing at once never put an order in two batches
     * and a correction submitted meanwhile keeps its order out. The days start no earlier than
     * {@code invoice-required-from}. Orders with a correction waiting, or with nothing left after the corrections, are
     * left out and listed. Nothing to put in: MSG380, and no batch is kept.
     */
    @Transactional
    @Override
    public EInvoiceBatchData create(AuthenticatedUser seller, EInvoiceBatchRequest request) {
        long storeId = request.storeId();
        requireStore(seller, storeId);
        if (!stores.existsById(storeId)) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "MSG52");
        }
        LocalDate from = request.from();
        LocalDate to = request.to();
        if (from.isAfter(to) || ChronoUnit.DAYS.between(from, to) + 1 > OrderEInvoices.MAX_DAYS) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG264", OrderEInvoices.MAX_DAYS);
        }
        LocalDate start = household.invoiceRequiredFrom();
        LocalDate first = from.isBefore(start) ? start : from;
        if (first.isAfter(to)) {
            throw nothingToBatch(from, to);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        EInvoiceBatch batch = batches.save(EInvoiceBatch.create(storeId, first, to, seller.id(), now));
        LocalDateTime begin = first.atStartOfDay();
        LocalDateTime end = to.plusDays(1).atStartOfDay();
        if (queries.batch(batch.getId(), storeId, begin, end, seller.id(), now).isEmpty()) {
            // The exception rolls the batch back.
            throw nothingToBatch(first, to);
        }
        queries.recordBatched(batch.getId(), SalesOrderHistory.ENTITY, SalesOrderHistory.EINVOICE_BATCHED,
                seller.id(), now);
        List<EInvoiceBatchData.Skipped> skipped = queries.unexported(storeId, begin, end).stream()
                .map(row -> new EInvoiceBatchData.Skipped(row.orderId(), row.completedAt(), row.openCorrection()
                        ? EInvoiceBatchData.Reason.OPEN_CORRECTION : EInvoiceBatchData.Reason.NOTHING_LEFT))
                .toList();
        return einvoices.batchData(batch, skipped);
    }

    @Transactional(readOnly = true)
    @Override
    public EInvoiceBatchData get(AuthenticatedUser seller, long batchId) {
        EInvoiceBatch batch = batches.findById(batchId)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "MSG384"));
        requireStore(seller, batch.getStoreId());
        return einvoices.batchData(batch, List.of());
    }

    /** Owner, or the Branch Manager of the store (MSG05 for another store's). */
    private static void requireStore(AuthenticatedUser seller, long storeId) {
        if (seller.role() != Role.OWNER && !Objects.equals(seller.storeId(), storeId)) {
            throw new BusinessException(HttpStatus.FORBIDDEN, "MSG05");
        }
    }

    private static BusinessException nothingToBatch(LocalDate from, LocalDate to) {
        return new BusinessException(HttpStatus.CONFLICT, "MSG380", from.format(DAY), to.format(DAY));
    }
}
