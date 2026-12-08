package fu.hl.g64.motorflow.report.helper;

import fu.hl.g64.motorflow.report.dto.SalesCollectionReport;
import fu.hl.g64.motorflow.report.dto.SalesCollectionReport.Figures;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static fu.hl.g64.motorflow.report.repository.ReportQueries.number;

/**
 * UC-89: the accountant's workbook, whole VND. HKD item 6a: every document carries its tax.
 * <ol>
 *     <li>Doanh thu: revenue and collection by day.</li>
 *     <li>Bán hàng: one row per completed order, sales order correction (negative when it takes money off) and deposit
 *     kept, with the invoice number and the VAT fixed on the order.</li>
 *     <li>Mua hàng: one row per supplier delivery, with the supplier's invoice.</li>
 *     <li>Nhập kho, Xuất kho: the stock movements of the deliveries, sales and returns to suppliers, summed as the
 *     Inventory Operations Report (UC-88) sums them.</li>
 *     <li>Chuyển kho: transfers between the household's stores; no invoice, no tax (NĐ 254 Điều 7.8.a).</li>
 *     <li>Thu tiền, Chứng từ điều chỉnh: payments verified and adjustment requests applied.</li>
 * </ol>
 */
@Component
public class AccountingWorkbook {

    private static final int WINDOW = 200;
    static final String NO_TAX = "Không lập hóa đơn, không tính thuế – chuyển kho nội bộ";

    /** What the sheets show, read for the period and store of the export. */
    public record Data(SalesCollectionReport daily, List<Map<String, Object>> sales,
                       List<Map<String, Object>> purchases, List<Map<String, Object>> stockIn,
                       List<Map<String, Object>> stockOut, List<Map<String, Object>> transfers,
                       List<Map<String, Object>> payments, List<Map<String, Object>> adjustments) {
    }

    public byte[] write(ReportScope scope, Data data, Map<Long, String> storeNames) {
        try (SXSSFWorkbook book = new SXSSFWorkbook(WINDOW); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Styles styles = new Styles(book);
            String store = scope.storeId() == null ? "Tất cả cửa hàng" : storeNames.get(scope.storeId());
            String title = "Từ %s đến %s - %s".formatted(scope.first(), scope.last(), store);

            revenue(book, styles, title, data.daily());
            sales(book, styles, title, data.sales());
            purchases(book, styles, title, data.purchases());
            stockIn(book, styles, title, data.stockIn());
            stockOut(book, styles, title, data.stockOut());
            transfers(book, styles, title, data.transfers());
            payments(book, styles, title, data.payments(), storeNames);
            adjustments(book, styles, title, data.adjustments());

            book.write(out);
            book.dispose();
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void revenue(SXSSFWorkbook book, Styles styles, String title, SalesCollectionReport daily) {
        Sheet revenue = sheet(book, styles, "Doanh thu", title, "Ngày", "Đơn hoàn tất", "Doanh thu",
                "Thu tiền đơn", "Hoàn tiền", "Thu nợ", "Tổng thu", "Bán chịu", "Điều chỉnh doanh thu",
                "Điều chỉnh thu tiền", "Điều chỉnh công nợ", "Thu cọc", "Trả lại cọc", "Cọc dùng cho đơn",
                "Cọc khách mất", "Thu tiền mặt", "Thu chuyển khoản");
        int r = 3;
        for (SalesCollectionReport.PeriodRow p : daily.periods()) {
            figures(revenue.createRow(r++), styles, p.from(), p.figures());
        }
        Row total = revenue.createRow(r++);
        text(total, 0, "Tổng", styles.bold);
        figuresFrom(total, 1, styles, daily.total());
        Row owed = revenue.createRow(r);
        text(owed, 0, "Công nợ còn lại cuối kỳ", styles.bold);
        money(owed, 2, daily.total().receivableAtEnd(), styles);
    }

    /** Orders and corrections add up to "Doanh thu" + "Điều chỉnh doanh thu"; deposits kept stay apart, untaxed. */
    private static void sales(SXSSFWorkbook book, Styles styles, String title, List<Map<String, Object>> rows) {
        Sheet sheet = sheet(book, styles, "Bán hàng", title, "Ngày", "Cửa hàng", "Mã địa điểm", "Chứng từ",
                "Đơn gốc", "Đã xuất HĐĐT", "Khách hàng", "MST người mua", "Hình thức", "Tổng tiền", "Tỷ lệ GTGT (%)",
                "Tiền GTGT", "Cọc khách mất");
        int r = 3;
        long amount = 0;
        long vat = 0;
        long kept = 0;
        for (Map<String, Object> s : rows) {
            Row row = sheet.createRow(r++);
            date(row, 0, s.get("at"), styles);
            text(row, 1, s.get("store_name"), null);
            text(row, 2, s.get("business_location_code"), null);
            String prefix = switch (String.valueOf(s.get("kind"))) {
                case "CORRECTION" -> "Điều chỉnh #";
                case "DEPOSIT_KEPT" -> "Cọc mất #";
                default -> "Đơn #";
            };
            text(row, 3, prefix + s.get("document_id"), null);
            text(row, 4, "#" + s.get("order_id"), null);
            // E-invoice export (PM 08/12): MotoFlow keeps no invoice number, only whether the order was exported.
            Object exported = s.get("einvoice_exported");
            text(row, 5, exported == null ? null : Boolean.TRUE.equals(exported) ? "Có" : "Chưa", null);
            text(row, 6, s.get("customer"), null);
            text(row, 7, s.get("buyer_tax_code"), null);
            text(row, 8, s.get("completion_type"), null);
            money(row, 9, nullable(s.get("amount")), styles);
            rate(row, 10, s.get("vat_rate"), styles);
            money(row, 11, nullable(s.get("vat_amount")), styles);
            money(row, 12, nullable(s.get("deposit_kept")), styles);
            amount += number(s.get("amount"));
            vat += number(s.get("vat_amount"));
            kept += number(s.get("deposit_kept"));
        }
        Row total = sheet.createRow(r);
        text(total, 0, "Tổng", styles.bold);
        money(total, 9, amount, styles);
        money(total, 11, vat, styles);
        money(total, 12, kept, styles);
    }

    private static void purchases(SXSSFWorkbook book, Styles styles, String title, List<Map<String, Object>> rows) {
        Sheet sheet = sheet(book, styles, "Mua hàng", title, "Phiếu nhập", "Ngày xác nhận", "Cửa hàng",
                "Nhà cung cấp", "MST nhà cung cấp", "Đơn mua", "Số chứng từ giao", "Số hóa đơn", "Ngày hóa đơn",
                "Tiền hàng", "Thuế suất (%)", "Tiền thuế", "Tổng thanh toán", "Hình thức trả",
                "Từ 5 triệu trả tiền mặt", "Tiền phiếu nhập");
        int r = 3;
        long beforeTax = 0;
        long vat = 0;
        long invoiced = 0;
        long received = 0;
        for (Map<String, Object> p : rows) {
            Row row = sheet.createRow(r++);
            Long total = nullable(p.get("supplier_invoice_total"));
            boolean cash = "CASH".equals(p.get("supplier_payment_method"));
            text(row, 0, "#" + p.get("receipt_id"), null);
            date(row, 1, p.get("confirmed_at"), styles);
            text(row, 2, p.get("store_name"), null);
            text(row, 3, p.get("supplier_name"), null);
            text(row, 4, p.get("supplier_tax_code"), null);
            text(row, 5, "#" + p.get("purchase_order_id"), null);
            text(row, 6, p.get("delivery_document_no"), null);
            text(row, 7, p.get("supplier_invoice_number"), null);
            date(row, 8, p.get("supplier_invoice_date"), styles);
            money(row, 9, nullable(p.get("supplier_invoice_amount_before_tax")), styles);
            rate(row, 10, p.get("supplier_invoice_vat_rate"), styles);
            money(row, 11, nullable(p.get("supplier_invoice_vat_amount")), styles);
            money(row, 12, total, styles);
            text(row, 13, p.get("supplier_payment_method"), null);
            // NĐ 68 Điều 6.1: from 5 million paid in cash, not a deductible cost.
            text(row, 14, cash && total != null && total >= 5_000_000 ? "Có" : null, null);
            money(row, 15, number(p.get("receipt_amount")), styles);
            beforeTax += number(p.get("supplier_invoice_amount_before_tax"));
            vat += number(p.get("supplier_invoice_vat_amount"));
            invoiced += number(total);
            received += number(p.get("receipt_amount"));
        }
        Row total = sheet.createRow(r);
        text(total, 0, "Tổng", styles.bold);
        money(total, 9, beforeTax, styles);
        money(total, 11, vat, styles);
        money(total, 12, invoiced, styles);
        money(total, 15, received, styles);
    }

    private static void stockIn(SXSSFWorkbook book, Styles styles, String title, List<Map<String, Object>> rows) {
        Sheet sheet = sheet(book, styles, "Nhập kho", title, "Ngày", "Cửa hàng", "Phiếu nhập", "Số hóa đơn đầu vào",
                "Loại", "SKU", "Tên phụ tùng", "ĐVT", "Số lượng", "Đơn giá", "Thành tiền");
        int r = 3;
        long quantity = 0;
        long value = 0;
        for (Map<String, Object> m : rows) {
            Row row = sheet.createRow(r++);
            long q = number(m.get("quantity"));
            long v = number(m.get("value"));
            date(row, 0, m.get("at"), styles);
            text(row, 1, m.get("store_name"), null);
            text(row, 2, m.get("receipt_id") == null ? null : "#" + m.get("receipt_id"), null);
            text(row, 3, m.get("supplier_invoice_number"), null);
            text(row, 4, m.get("movement_type"), null);
            part(row, 5, m);
            money(row, 8, q, styles);
            money(row, 9, unitPrice(v, q), styles);
            money(row, 10, v, styles);
            quantity += q;
            value += v;
        }
        Row total = sheet.createRow(r);
        text(total, 0, "Tổng", styles.bold);
        money(total, 8, quantity, styles);
        money(total, 10, value, styles);
    }

    /** Quantities and cost as they left: a sale at the order's price and VAT rate, a return against its delivery. */
    private static void stockOut(SXSSFWorkbook book, Styles styles, String title, List<Map<String, Object>> rows) {
        Sheet sheet = sheet(book, styles, "Xuất kho", title, "Ngày", "Cửa hàng", "Loại", "Chứng từ", "Hóa đơn NCC",
                "Tỷ lệ GTGT (%)", "SKU", "Tên phụ tùng", "ĐVT", "Số lượng", "Giá vốn", "Đơn giá bán", "Thành tiền bán");
        int r = 3;
        long quantity = 0;
        long cost = 0;
        long sold = 0;
        for (Map<String, Object> m : rows) {
            Row row = sheet.createRow(r++);
            boolean sale = "SALE_ISSUE".equals(m.get("movement_type"));
            long q = -number(m.get("quantity"));
            long c = -number(m.get("value"));
            Long price = sale ? nullable(m.get("sale_price")) : null;
            date(row, 0, m.get("at"), styles);
            text(row, 1, m.get("store_name"), null);
            text(row, 2, sale ? "Bán hàng" : "Trả nhà cung cấp", null);
            text(row, 3, sale ? "Đơn #" + m.get("sales_order_id")
                    : m.get("receipt_id") == null ? null : "Phiếu nhập #" + m.get("receipt_id"), null);
            text(row, 4, sale ? null : m.get("supplier_invoice_number"), null);
            rate(row, 5, sale ? m.get("vat_rate") : null, styles);
            part(row, 6, m);
            money(row, 9, q, styles);
            money(row, 10, c, styles);
            money(row, 11, price, styles);
            money(row, 12, price == null ? null : price * q, styles);
            quantity += q;
            cost += c;
            sold += price == null ? 0 : price * q;
        }
        Row total = sheet.createRow(r);
        text(total, 0, "Tổng", styles.bold);
        money(total, 9, quantity, styles);
        money(total, 10, cost, styles);
        money(total, 12, sold, styles);
    }

    private static void transfers(SXSSFWorkbook book, Styles styles, String title, List<Map<String, Object>> rows) {
        Sheet sheet = sheet(book, styles, "Chuyển kho", title, "Lệnh chuyển", "Kho nguồn", "Kho đích", "Ngày xuất",
                "Ngày nhận", "SKU", "Tên phụ tùng", "ĐVT", "Số lượng xuất", "Số lượng nhận", "Trả về kho nguồn",
                "Còn lệch cuối kỳ", "Giá vốn", "Thuế");
        int r = 3;
        long dispatched = 0;
        long received = 0;
        long cost = 0;
        for (Map<String, Object> t : rows) {
            Row row = sheet.createRow(r++);
            long out = number(t.get("dispatched"));
            long in = number(t.get("received"));
            long back = number(t.get("returned"));
            text(row, 0, "#" + t.get("transfer_order_id"), null);
            text(row, 1, t.get("source_name"), null);
            text(row, 2, t.get("dest_name"), null);
            date(row, 3, t.get("dispatched_at"), styles);
            date(row, 4, t.get("received_at"), styles);
            part(row, 5, t);
            money(row, 8, out, styles);
            money(row, 9, in, styles);
            money(row, 10, back, styles);
            // From the start of the order to the end of the period (R-01); the other quantities are the period's.
            money(row, 11, number(t.get("outstanding")), styles);
            money(row, 12, number(t.get("cost")), styles);
            text(row, 13, NO_TAX, null);
            dispatched += out;
            received += in;
            cost += number(t.get("cost"));
        }
        Row total = sheet.createRow(r);
        text(total, 0, "Tổng", styles.bold);
        money(total, 8, dispatched, styles);
        money(total, 9, received, styles);
        money(total, 12, cost, styles);
    }

    private static void payments(SXSSFWorkbook book, Styles styles, String title, List<Map<String, Object>> rows,
                                 Map<Long, String> storeNames) {
        Sheet paid = sheet(book, styles, "Thu tiền", title, "Mã", "Ngày xác nhận", "Loại", "Cửa hàng", "Đơn",
                "Khách hàng", "Phương thức", "Mã giao dịch", "Số tiền");
        int r = 3;
        for (Map<String, Object> p : rows) {
            Row row = paid.createRow(r++);
            text(row, 0, "#" + p.get("id"), null);
            date(row, 1, p.get("verified_at"), styles);
            text(row, 2, p.get("payment_type"), null);
            text(row, 3, storeNames.get(p.get("store_id") == null ? null : number(p.get("store_id"))), null);
            text(row, 4, p.get("sales_order_id") == null ? null : "#" + p.get("sales_order_id"), null);
            text(row, 5, p.get("customer"), null);
            text(row, 6, p.get("payment_method"), null);
            text(row, 7, p.get("transaction_reference"), null);
            long amount = number(p.get("amount"));
            // Money given back (a refund, a deposit given back) leaves the store.
            Object type = p.get("payment_type");
            boolean givenBack = "REFUND".equals(type) || "DEPOSIT_REFUND".equals(type);
            money(row, 8, givenBack ? -amount : amount, styles);
        }
    }

    private static void adjustments(SXSSFWorkbook book, Styles styles, String title,
                                    List<Map<String, Object>> rows) {
        Sheet adjusted = sheet(book, styles, "Chứng từ điều chỉnh", title, "Đề nghị", "Ngày áp dụng", "Loại",
                "Cửa hàng", "Chứng từ gốc", "Lý do", "Người đề nghị", "Người duyệt", "Thay đổi tiền",
                "Thay đổi giá trị kho");
        int r = 3;
        for (Map<String, Object> a : rows) {
            Row row = adjusted.createRow(r++);
            text(row, 0, "#" + a.get("id"), null);
            date(row, 1, a.get("applied_at"), styles);
            text(row, 2, a.get("adjustment_type"), null);
            text(row, 3, a.get("store_name"), null);
            text(row, 4, a.get("source"), null);
            text(row, 5, a.get("reason"), null);
            text(row, 6, a.get("requested_by"), null);
            text(row, 7, a.get("decided_by"), null);
            money(row, 8, number(a.get("amount_change")), styles);
            money(row, 9, number(a.get("stock_value_change")), styles);
        }
    }

    // ------------------------------------------------------------------------------------------------------------

    private static Sheet sheet(SXSSFWorkbook book, Styles styles, String name, String title, String... headers) {
        SXSSFSheet sheet = book.createSheet(name);
        text(sheet.createRow(0), 0, name, styles.title);
        text(sheet.createRow(1), 0, title, null);
        Row header = sheet.createRow(2);
        for (int i = 0; i < headers.length; i++) {
            text(header, i, headers[i], styles.bold);
            sheet.setColumnWidth(i, Math.max(12, headers[i].length() + 4) * 256);
        }
        sheet.createFreezePane(0, 3);
        return sheet;
    }

    private static void figures(Row row, Styles styles, LocalDate day, Figures f) {
        Cell cell = row.createCell(0);
        cell.setCellValue(day);
        cell.setCellStyle(styles.date);
        figuresFrom(row, 1, styles, f);
    }

    private static void figuresFrom(Row row, int from, Styles styles, Figures f) {
        long[] values = {f.completedOrders(), f.revenue(), f.orderPayments(), f.refunds(), f.debtCollected(),
                f.totalCollected(), f.creditSales(), f.revenueCorrections(), f.collectionCorrections(),
                f.receivableCorrections(), f.depositsReceived(), f.depositsRefunded(), f.depositsApplied(),
                f.depositsForfeited(), f.cashCollected(), f.transferCollected()};
        for (int i = 0; i < values.length; i++) {
            money(row, from + i, values[i], styles);
        }
    }

    /** SKU, part name and unit in three columns from {@code column}. */
    private static void part(Row row, int column, Map<String, Object> source) {
        text(row, column, source.get("sku"), null);
        text(row, column + 1, source.get("part_name"), null);
        text(row, column + 2, source.get("base_unit"), null);
    }

    /** The value of one unit, rounded half up; none when the quantity nets to 0. */
    private static Long unitPrice(long value, long quantity) {
        return quantity == 0 ? null : BigDecimal.valueOf(value)
                .divide(BigDecimal.valueOf(quantity), 0, RoundingMode.HALF_UP).longValue();
    }

    private static Long nullable(Object value) {
        return value == null ? null : number(value);
    }

    private static void text(Row row, int column, Object value, CellStyle style) {
        Cell cell = row.createCell(column);
        if (value != null) {
            cell.setCellValue(value.toString());
        }
        if (style != null) {
            cell.setCellStyle(style);
        }
    }

    private static void money(Row row, int column, Long value, Styles styles) {
        Cell cell = row.createCell(column);
        if (value != null) {
            cell.setCellValue(value);
        }
        cell.setCellStyle(styles.money);
    }

    private static void rate(Row row, int column, Object value, Styles styles) {
        Cell cell = row.createCell(column);
        if (value instanceof BigDecimal rate) {
            cell.setCellValue(rate.doubleValue());
        }
        cell.setCellStyle(styles.rate);
    }

    private static void date(Row row, int column, Object value, Styles styles) {
        Cell cell = row.createCell(column);
        if (value instanceof Timestamp t) {
            cell.setCellValue(t.toLocalDateTime());
            cell.setCellStyle(styles.dateTime);
        } else if (value instanceof java.sql.Date d) {
            cell.setCellValue(d.toLocalDate());
            cell.setCellStyle(styles.date);
        }
    }

    private static final class Styles {
        final CellStyle title;
        final CellStyle bold;
        final CellStyle money;
        final CellStyle rate;
        final CellStyle date;
        final CellStyle dateTime;

        Styles(SXSSFWorkbook book) {
            CreationHelper helper = book.getCreationHelper();
            Font boldFont = book.createFont();
            boldFont.setBold(true);
            Font titleFont = book.createFont();
            titleFont.setBold(true);
            titleFont.setFontHeightInPoints((short) 14);
            title = book.createCellStyle();
            title.setFont(titleFont);
            bold = book.createCellStyle();
            bold.setFont(boldFont);
            money = book.createCellStyle();
            money.setDataFormat(helper.createDataFormat().getFormat("#,##0"));
            rate = book.createCellStyle();
            rate.setDataFormat(helper.createDataFormat().getFormat("0.##"));
            date = book.createCellStyle();
            date.setDataFormat(helper.createDataFormat().getFormat("dd/mm/yyyy"));
            dateTime = book.createCellStyle();
            dateTime.setDataFormat(helper.createDataFormat().getFormat("dd/mm/yyyy hh:mm"));
        }
    }
}
