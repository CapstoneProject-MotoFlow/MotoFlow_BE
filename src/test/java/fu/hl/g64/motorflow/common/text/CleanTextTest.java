package fu.hl.g64.motorflow.common.text;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CleanTextTest {

    @Test
    void removesNulAndInvisibleFormatCharactersOnly() {
        assertThat(CleanText.of(null)).isNull();
        assertThat(CleanText.of("Nguyễn Văn An")).isEqualTo("Nguyễn Văn An");
        assertThat(CleanText.of("a\u0000b")).isEqualTo("ab");
        assertThat(CleanText.of("​")).isEmpty();
        assertThat(CleanText.of("﻿Anh ‮Bình‍")).isEqualTo("Anh Bình");
        assertThat(CleanText.of("dòng 1\ndòng 2\t")).isEqualTo("dòng 1\ndòng 2\t");
    }
}
