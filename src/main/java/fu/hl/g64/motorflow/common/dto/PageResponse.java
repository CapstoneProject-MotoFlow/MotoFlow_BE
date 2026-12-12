package fu.hl.g64.motorflow.common.dto;

import org.springframework.data.domain.Page;

import java.util.List;

/** One page of a list. {@code page} starts at 0. */
public record PageResponse<T>(List<T> items, long totalItems, int page, int size) {

    /** The offset page * 100 must fit an int; no list is anywhere near this long. */
    private static final int MAX_PAGE = 1_000_000;

    /** The page number to read for what the client sent. */
    public static int pageNo(int requested) {
        return Math.clamp(requested, 0, MAX_PAGE);
    }

    public static <T> PageResponse<T> of(Page<?> page, List<T> items) {
        return new PageResponse<>(items, page.getTotalElements(), page.getNumber(), page.getSize());
    }
}
