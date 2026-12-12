package fu.hl.g64.motorflow.common.text;

import java.util.regex.Pattern;

/** Java twin of the SQL function phone_key (V39): a phone number in one form, however it was typed. */
public final class PhoneKey {

    private static final Pattern NOT_DIGIT = Pattern.compile("[^0-9]");
    private static final Pattern COUNTRY_CODE = Pattern.compile("^(00)?840?([0-9]{9,10})$");
    private static final Pattern TYPED_PHONE = Pattern.compile("[0-9+ .()-]*[0-9][0-9+ .()-]*");
    private static final Pattern STARTS_WITH_COUNTRY_CODE = Pattern.compile("^(\\+|00)840?");

    private PhoneKey() {
    }

    public static String of(String phone) {
        return COUNTRY_CODE.matcher(NOT_DIGIT.matcher(phone).replaceAll("")).replaceFirst("0$2");
    }

    /** The part of a phone number in search text, in the same form; null when the text is not one. */
    public static String searched(String text) {
        String typed = text.strip();
        if (!TYPED_PHONE.matcher(typed).matches()) {
            return null;
        }
        String compact = typed.replaceAll("[ .()-]", "");
        return of(STARTS_WITH_COUNTRY_CODE.matcher(compact).replaceFirst("0"));
    }
}
