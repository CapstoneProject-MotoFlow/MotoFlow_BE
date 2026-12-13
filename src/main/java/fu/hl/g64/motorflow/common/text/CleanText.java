package fu.hl.g64.motorflow.common.text;

import org.springframework.boot.jackson.JacksonComponent;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.jdk.StringDeserializer;

/**
 * IT 13/12: every text the API reads, in a JSON body ({@link CleanText} itself) or a request parameter
 * ({@code CleanTextBinding}), loses the NUL character and the invisible format characters (zero-width space,
 * direction marks, byte order mark). PostgreSQL cannot store NUL (a server error before), and a name made only of
 * invisible characters is then blank, so @NotBlank refuses it with the field's own message.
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
            boolean drop = c == '\u0000' || Character.getType(c) == Character.FORMAT;
            if (drop && clean == null) {
                clean = new StringBuilder(value.length()).append(value, 0, i);
            } else if (!drop && clean != null) {
                clean.append(c);
            }
        }
        return clean == null ? value : clean.toString();
    }

    @Override
    public String deserialize(JsonParser parser, DeserializationContext context) throws JacksonException {
        return of(super.deserialize(parser, context));
    }
}
