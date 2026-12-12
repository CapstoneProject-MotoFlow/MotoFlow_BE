package fu.hl.g64.motorflow.common.error;

import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.time.LocalDateTime;

/** Refuses to save a form over a change somebody else saved after it was opened (MSG391). */
public final class EditConflict {

    private EditConflict() {
    }

    /**
     * {@code opened} is the updatedAt the form was opened with; null (an older client) skips the check. Less than a
     * millisecond apart is the same save: the database rounds the clock's digits.
     */
    public static void require(LocalDateTime opened, LocalDateTime current) {
        if (opened != null && Duration.between(opened, current).abs().toMillis() >= 1) {
            throw new BusinessException(HttpStatus.CONFLICT, "MSG391");
        }
    }
}
