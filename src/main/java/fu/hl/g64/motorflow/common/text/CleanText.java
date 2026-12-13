package fu.hl.g64.motorflow.common.text;

import org.springframework.boot.jackson.JacksonComponent;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.jdk.StringDeserializer;

/**
 * IT 13/12: every text the API reads, in a JSON body ({@link CleanText} itself) or a request parameter
 * ({@code CleanTextBinding}), loses NUL and the invisible characters that only hide or reorder text: zero-width
 * space and joiners (U+200B–U+200F), direction marks (U+202A–U+202E), word joiner and invisible operators
 * (U+2060–U+2064) and the byte order mark (U+FEFF). PostgreSQL cannot store NUL (a server error before), and a name
 * made only of such characters is then blank, so @NotBlank refuses it with the field's own message. A zero-width
 * joiner between two visible characters is kept, so emoji made of several parts stay whole (review 13/12, R-02).
 */
@JacksonComponent
public class CleanText extends StringDeserializer {

    public static String of(String value) {
        if (value == null) {
            return null;
        }
        StringBuilder clean = null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean drop = invisible(c) && !(c == '\u200D' && joins(value, i));
            if (drop && clean == null) {
                clean = new StringBuilder(value.length()).append(value, 0, i);
            } else if (!drop && clean != null) {
                clean.append(c);
            }
        }
        return clean == null ? value : clean.toString();
    }

    private static boolean invisible(char c) {
        return c == '\u0000' || (c >= '\u200B' && c <= '\u200F') || (c >= '\u202A' && c <= '\u202E')
                || (c >= '\u2060' && c <= '\u2064') || c == '\uFEFF';
    }

    /** A zero-width joiner with a visible character on both sides, as inside an emoji sequence. */
    private static boolean joins(String value, int at) {
        return at > 0 && at < value.length() - 1 && visible(value.charAt(at - 1)) && visible(value.charAt(at + 1));
    }

    private static boolean visible(char c) {
        return !invisible(c) && !Character.isWhitespace(c);
    }

    @Override
    public String deserialize(JsonParser parser, DeserializationContext context) throws JacksonException {
        return of(super.deserialize(parser, context));
    }
}
