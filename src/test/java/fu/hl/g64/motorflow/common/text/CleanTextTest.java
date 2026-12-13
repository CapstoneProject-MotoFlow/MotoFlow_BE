package fu.hl.g64.motorflow.common.text;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CleanTextTest {

    @Test
    void removesNulAndInvisibleFormatCharactersOnly() {
        assertThat(CleanText.of(null)).isNull();
        assertThat(CleanText.of("Nguyễn Văn An")).isEqualTo("Nguyễn Văn An");
        assertThat(CleanText.of("a\u0000b")).isEqualTo("ab");
        assertThat(CleanText.of("\u200b")).isEmpty();
        assertThat(CleanText.of("\ufeffAnh \u202eBình\u200d")).isEqualTo("Anh Bình");
        // Review 13/12 (R-02): a joiner inside an emoji and other format characters (soft hyphen) are kept.
        String family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67";
        assertThat(CleanText.of("Ghi chú " + family)).isEqualTo("Ghi chú " + family);
        assertThat(CleanText.of("\u200d")).isEmpty();
        assertThat(CleanText.of("a\u00adb")).isEqualTo("a\u00adb");
        assertThat(CleanText.of("dòng 1\ndòng 2\t")).isEqualTo("dòng 1\ndòng 2\t");
    }
}
