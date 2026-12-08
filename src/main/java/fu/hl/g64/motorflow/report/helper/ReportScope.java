package fu.hl.g64.motorflow.report.helper;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.store.repository.StoreRepository;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * The store and the days a report covers. A Branch Manager sees only their own store (MSG05 for another one); Owner
 * sees every store or the one chosen (MSG52 when it does not exist). The period runs from {@code first} to
 * {@code last}, both included: the current month up to today by default, at most 366 days (MSG264).
 */
public record ReportScope(Long storeId, LocalDate first, LocalDate last) {

    public static final long MAX_DAYS = 366;

    public static ReportScope of(AuthenticatedUser user, Long storeId, LocalDate from, LocalDate to, LocalDate today,
                                 StoreRepository stores) {
        storeId = store(user, storeId, stores);
        LocalDate last = to != null ? to : (from != null && from.isAfter(today) ? from : today);
        LocalDate first = from != null ? from : last.withDayOfMonth(1);
        return new ReportScope(storeId, first, checked(first, last, MAX_DAYS));
    }

    /**
     * As {@link #of}, but a single day by default (today, or the one day given) and at most {@code maxDays} (MSG264);
     * the e-invoice list of the sales report (PM 08/12).
     */
    public static ReportScope days(AuthenticatedUser user, Long storeId, LocalDate from, LocalDate to, LocalDate today,
                                   StoreRepository stores, long maxDays) {
        storeId = store(user, storeId, stores);
        LocalDate last = to != null ? to : from != null ? from : today;
        LocalDate first = from != null ? from : last;
        return new ReportScope(storeId, first, checked(first, last, maxDays));
    }

    private static Long store(AuthenticatedUser user, Long storeId, StoreRepository stores) {
        if (user.role() != Role.OWNER) {
            if (storeId != null && !storeId.equals(user.storeId())) {
                throw new BusinessException(HttpStatus.FORBIDDEN, "MSG05");
            }
            return user.storeId();
        }
        if (storeId != null && !stores.existsById(storeId)) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "MSG52");
        }
        return storeId;
    }

    private static LocalDate checked(LocalDate first, LocalDate last, long maxDays) {
        if (first.isAfter(last) || ChronoUnit.DAYS.between(first, last) + 1 > maxDays) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG264", maxDays);
        }
        return last;
    }

    /** The first moment of the period. */
    public LocalDateTime start() {
        return first.atStartOfDay();
    }

    /** The first moment after the period. */
    public LocalDateTime end() {
        return last.plusDays(1).atStartOfDay();
    }
}
