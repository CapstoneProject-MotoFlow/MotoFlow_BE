package fu.hl.g64.motorflow.sales.einvoice;

import fu.hl.g64.motorflow.sales.repository.SalesInvoiceIssueRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/**
 * HKD item 2c: the e-invoice gateway of this release, a simulator the team wrote; its invoices have no legal value and
 * nothing is sent to the tax authority.
 * <ul>
 *     <li>Symbol {@code GL-2C<yy>M<store id>}: one per store, as each cash register has its own symbol, and a new one
 *     each year, so numbers start again from 1 (NĐ 254 Phụ lục mục 2.a; TT 91 Phụ lục I).</li>
 *     <li>Numbers go up within a symbol, at most 8 digits. It keeps no data of its own: the next number comes from the
 *     invoices already issued, read while the store's numbering is held for the transaction.</li>
 *     <li>Tax-authority and lookup codes start with {@code SIM-}, unlike real ones.</li>
 *     <li>It refuses an invoice without the household's tax code, or with a buyer tax code that is not 10 digits, or 13
 *     written 10-3.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class SimulatedInvoiceGateway implements InvoiceGateway {

    public static final String PROVIDER = "SIMULATOR";
    private static final int LAST_NUMBER = 99_999_999;
    private static final Pattern TAX_CODE = Pattern.compile("\\d{10}(-?\\d{3})?");

    private final SalesInvoiceIssueRepository issues;

    @Override
    public InvoiceIssueResult issue(InvoiceIssueRequest request) {
        check(request);
        String symbol = symbol(request.storeId(), request.issuedAt().getYear());
        issues.lockStoreNumbering(request.storeId());
        int number = issues.maxNumber(symbol) + 1;
        if (number > LAST_NUMBER) {
            throw new InvoiceIssueException("ký hiệu " + symbol + " đã dùng hết số");
        }
        return new InvoiceIssueResult(PROVIDER, symbol, number, "SIM-" + code(8), "SIM-" + code(5),
                request.issuedAt());
    }

    /** What the simulator refuses before giving a number. */
    static void check(InvoiceIssueRequest request) {
        if (!StringUtils.hasText(request.seller().taxCode())) {
            throw new InvoiceIssueException("chưa có mã số thuế của hộ kinh doanh");
        }
        InvoiceIssueRequest.Buyer buyer = request.buyer();
        if (buyer != null && StringUtils.hasText(buyer.taxCode())
                && !TAX_CODE.matcher(buyer.taxCode().strip()).matches()) {
            throw new InvoiceIssueException("mã số thuế người mua " + buyer.taxCode().strip()
                    + " phải có 10 hoặc 13 chữ số");
        }
    }

    static String symbol(long storeId, int year) {
        return "GL-2C%02dM%d".formatted(year % 100, storeId);
    }

    /** Random upper-case hex, two characters a byte. */
    private static String code(int bytes) {
        byte[] random = new byte[bytes];
        ThreadLocalRandom.current().nextBytes(random);
        return HexFormat.of().withUpperCase().formatHex(random);
    }
}
