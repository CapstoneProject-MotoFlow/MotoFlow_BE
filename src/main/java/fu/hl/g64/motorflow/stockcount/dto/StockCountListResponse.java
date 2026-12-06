package fu.hl.g64.motorflow.stockcount.dto;

import fu.hl.g64.motorflow.common.dto.PageResponse;
import fu.hl.g64.motorflow.inventory.entity.enums.CountType;
import fu.hl.g64.motorflow.inventory.entity.enums.ScopeType;
import fu.hl.g64.motorflow.inventory.entity.enums.StockCountStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * UC-90: the counts the user may see, and for a Branch Manager the Owner's PENDING requests to their store (empty for
 * everyone else). An empty page is no error; the screen shows MSG01.
 */
public record StockCountListResponse(PageResponse<Row> counts, List<CountRequestResponse> pendingRequests) {

    /**
     * One count of the list.
     *
     * @param lineCount           number of lines of the count
     * @param counterNames        full names of the people holding a counting task of the count, sorted
     * @param differenceLineCount lines that need approval; null for the Staff view and for counts not yet awaiting
     *                            approval or completed
     * @param differenceValue     value of the quantity differences (counted minus book) at the part's current moving
     *                            average, as on the detail; a change in damaged quantity is not valued. Owner only;
     *                            null when no differing line has an average
     */
    public record Row(
            long id,
            long storeId,
            String storeName,
            CountType countType,
            LocalDate countDate,
            ScopeType scopeType,
            String scopeNote,
            StockCountStatus status,
            Long stockCountRequestId,
            LocalDateTime createdAt,
            LocalDateTime confirmedAt,
            int lineCount,
            List<String> counterNames,
            Integer differenceLineCount,
            BigDecimal differenceValue) {
    }
}
