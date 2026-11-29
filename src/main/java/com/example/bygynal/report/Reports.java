package com.example.bygynal.report;

import com.example.bygynal.order.OrderView;
import com.example.bygynal.stats.Stats;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/**
 * Отчёты в Excel (.xlsx): отчёт заведения за период, отчёт сервиса и реестр платежей.
 * Итоговые строки — формулы Excel, поэтому таблицы можно дополнять и пересчитывать.
 * «Продано» — оплаченные и не отменённые заказы; «выручка» — выданные и не забранные заказы (деньги остаются у заведения).
 */
@Service
public class Reports {
    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private final Stats stats;

    public Reports(Stats stats) { this.stats = stats; }

    // ---------- отчёт заведения ----------

    public byte[] establishment(UUID establishmentId, String placeName, LocalDate from, LocalDate to) {
        try (Book b = new Book()) {
            Stats.Establishment total = stats.establishment(establishmentId, from, to);
            Sheet s = b.sheet("Итоги");
            int r = b.title(s, "Отчёт заведения «" + placeName + "»", "Период: " + D.format(from) + " – " + D.format(to) + " (по дате выдачи)");
            r = b.pairs(s, r, new Object[][]{
                {"Продано порций", total.sold()}, {"Выдано порций", total.issued()},
                {"Не забрано заказов", total.expired()}, {"Доля неявок", total.noShowPercent() / 100.0},
                {"Выручка, сом", total.revenue()}});
            b.note(s, r + 1, "Продано — оплаченные и не отменённые заказы. Выручка — выданные и не забранные заказы.");
            s.setColumnWidth(0, 30 * 256); s.setColumnWidth(1, 18 * 256);
            Book.printable(s);

            days(b, stats.establishmentByDay(establishmentId, from, to));

            Sheet o = b.sheet("По наборам");
            b.header(o, "Дата выдачи", "Набор", "Категория", "Цена, сом", "Порций", "Продано", "Выдано", "Не забрано", "Выручка, сом");
            List<Stats.OfferRow> offers = stats.establishmentOffers(establishmentId, from, to);
            int row = 1;
            for (Stats.OfferRow x : offers)
                b.row(o, row++, x.day(), x.title(), x.category(), x.price(), x.total(), x.sold(), x.issued(), x.expired(), x.revenue());
            b.totals(o, row, 1, offers.size(), 4, 5, 6, 7, 8);
            b.finish(o, new int[]{13, 34, 18, 12, 10, 10, 10, 12, 14}, offers.size());

            categories(b, stats.establishmentByCategory(establishmentId, from, to));
            orders(b, stats.orders(establishmentId, from, to), false);
            return b.bytes();
        }
    }

    // ---------- отчёт сервиса ----------

    public byte[] service(LocalDate from, LocalDate to) {
        try (Book b = new Book()) {
            Stats.ServiceStats t = stats.service(from, to);
            Sheet s = b.sheet("Итоги");
            int r = b.title(s, "Отчёт сервиса BugunAL", "Период: " + D.format(from) + " – " + D.format(to));
            r = b.pairs(s, r, new Object[][]{
                {"Спасено порций (выдано)", t.saved()}, {"Оборот за вычетом возвратов, сом", t.turnover()},
                {"Возвратов", t.refunds()}, {"Возвращено, сом", t.refundSum()}, {"Ошибок возврата", t.failedRefunds()},
                {"Активных заведений", t.activeEstablishments()}, {"Активных покупателей", t.activeBuyers()},
                {"Доля неявок", t.noShowPercent() / 100.0}});
            s.setColumnWidth(0, 36 * 256); s.setColumnWidth(1, 18 * 256);
            Book.printable(s);

            days(b, stats.serviceByDay(from, to));

            Sheet p = b.sheet("По заведениям");
            b.header(p, "Заведение", "Тип", "Наборов", "Продано порций", "Выдано", "Не забрано", "Неявки", "Выручка, сом");
            List<Stats.PlaceRow> places = stats.serviceByEstablishment(from, to);
            int row = 1;
            for (Stats.PlaceRow x : places)
                b.row(p, row++, x.name(), x.type() == null ? "" : x.type(), x.offers(), x.portions(), x.issued(), x.expired(), x.noShowPercent() / 100.0, x.revenue());
            b.totals(p, row, 1, places.size(), 2, 3, 4, 5, 7);
            b.finish(p, new int[]{32, 14, 10, 14, 10, 12, 10, 14}, places.size());

            categories(b, stats.serviceByCategory(from, to));
            orders(b, stats.orders(null, from, to), true);
            return b.bytes();
        }
    }

    // ---------- реестр платежей ----------

    public byte[] payments(LocalDate from, LocalDate to) {
        try (Book b = new Book()) {
            Sheet s = b.sheet("Платежи");
            b.header(s, "Дата и время", "Вид", "Статус", "Сумма, сом", "Заказ №", "Заведение", "Покупатель", "Идентификатор платежа", "Комментарий");
            List<Stats.PaymentRow> rows = stats.payments(from, to);
            int row = 1;
            for (Stats.PaymentRow x : rows) {
                boolean refund = "REFUND".equals(x.kind());
                b.row(s, row++, x.created(), refund ? "Возврат" : "Оплата", status(x.status()),
                    refund ? x.amount().negate() : x.amount(), x.order(), x.place(), x.buyer(), x.providerId(), x.reason() == null ? "" : x.reason());
            }
            b.successTotal(s, row, rows.size(), 2, 3, "Успешно");
            b.finish(s, new int[]{18, 10, 12, 13, 10, 26, 22, 38, 40}, rows.size());
            b.note(s, row + 2, "Период: " + D.format(from) + " – " + D.format(to) + ". Возвраты указаны со знаком минус. "
                + "Итог учитывает только успешные операции: оплаты за вычетом выполненных возвратов.");
            return b.bytes();
        }
    }

    // ---------- общие листы ----------

    private void days(Book b, List<Stats.DayPoint> days) {
        Sheet s = b.sheet("По дням");
        b.header(s, "Дата выдачи", "Заказов", "Порций", "Выручка, сом");
        int row = 1;
        for (Stats.DayPoint d : days) b.row(s, row++, d.day(), d.orders(), d.portions(), d.revenue());
        b.totals(s, row, 1, days.size(), 1, 2, 3);
        b.finish(s, new int[]{14, 10, 10, 14}, days.size());
        if (!days.isEmpty()) b.chart(s, days.size());
    }

    private void categories(Book b, List<Stats.CategoryRow> rows) {
        Sheet s = b.sheet("По категориям");
        b.header(s, "Категория", "Заказов", "Порций", "Выручка, сом");
        int row = 1;
        for (Stats.CategoryRow x : rows) b.row(s, row++, x.name(), x.orders(), x.portions(), x.revenue());
        b.totals(s, row, 1, rows.size(), 1, 2, 3);
        b.finish(s, new int[]{24, 10, 10, 14}, rows.size());
    }

    private void orders(Book b, List<Stats.OrderRow> rows, boolean withPlace) {
        Sheet s = b.sheet("Заказы");
        if (withPlace) b.header(s, "Заказ №", "Оформлен", "Дата выдачи", "Заведение", "Набор", "Порций", "Сумма, сом", "Статус", "Возврат", "Покупатель");
        else b.header(s, "Заказ №", "Оформлен", "Дата выдачи", "Набор", "Порций", "Сумма, сом", "Статус", "Возврат", "Покупатель");
        int row = 1;
        for (Stats.OrderRow x : rows) {
            String st = OrderView.Status.valueOf(x.status()).title, rf = OrderView.Refund.valueOf(x.refund()).title;
            if (withPlace) b.row(s, row++, x.number(), x.created(), x.day(), x.place(), x.title(), x.quantity(), x.amount(), st, rf, x.buyer());
            else b.row(s, row++, x.number(), x.created(), x.day(), x.title(), x.quantity(), x.amount(), st, rf, x.buyer());
        }
        b.finish(s, withPlace ? new int[]{10, 17, 13, 26, 30, 9, 12, 20, 16, 22} : new int[]{10, 17, 13, 30, 9, 12, 20, 16, 22}, rows.size());
    }

    private static String status(String s) {
        return switch (s) { case "SUCCEEDED" -> "Успешно"; case "FAILED" -> "Ошибка"; case "PENDING" -> "В обработке"; default -> s; };
    }

    /** Книга Excel со стилями отчёта. */
    private static final class Book implements AutoCloseable {
        final XSSFWorkbook wb = new XSSFWorkbook();
        final CellStyle header, money, integer, date, dateTime, percent, bold, boldMoney, boldInteger, text, title, subtitle, note;

        Book() {
            DataFormat f = wb.createDataFormat();
            Font b = wb.createFont(); b.setBold(true);
            Font big = wb.createFont(); big.setBold(true); big.setFontHeightInPoints((short) 14); big.setColor(IndexedColors.DARK_GREEN.getIndex());
            Font grey = wb.createFont(); grey.setItalic(true); grey.setColor(IndexedColors.GREY_50_PERCENT.getIndex());
            header = wb.createCellStyle(); header.setFont(b); header.setWrapText(true); header.setVerticalAlignment(VerticalAlignment.CENTER);
            header.setFillForegroundColor(IndexedColors.LIGHT_GREEN.getIndex()); header.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            border(header);
            text = cell(null, false); money = cell(f.getFormat("#,##0.00"), false); integer = cell(f.getFormat("#,##0"), false);
            date = cell(f.getFormat("dd.mm.yyyy"), false); dateTime = cell(f.getFormat("dd.mm.yyyy hh:mm"), false); percent = cell(f.getFormat("0%"), false);
            bold = cell(null, true); boldMoney = cell(f.getFormat("#,##0.00"), true); boldInteger = cell(f.getFormat("#,##0"), true);
            title = wb.createCellStyle(); title.setFont(big);
            subtitle = wb.createCellStyle(); subtitle.setFont(grey);
            note = wb.createCellStyle(); note.setFont(grey);
            for (CellStyle st : new CellStyle[]{bold, boldMoney, boldInteger}) { st.setFont(b); }
        }

        private CellStyle cell(Short format, boolean strong) {
            CellStyle s = wb.createCellStyle();
            if (format != null) s.setDataFormat(format);
            border(s);
            if (strong) { s.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex()); s.setFillPattern(FillPatternType.SOLID_FOREGROUND); }
            return s;
        }

        private static void border(CellStyle s) {
            s.setBorderBottom(BorderStyle.THIN); s.setBorderTop(BorderStyle.THIN); s.setBorderLeft(BorderStyle.THIN); s.setBorderRight(BorderStyle.THIN);
        }

        Sheet sheet(String name) { return wb.createSheet(name); }

        int title(Sheet s, String text, String sub) {
            s.createRow(0).createCell(0).setCellValue(text); s.getRow(0).getCell(0).setCellStyle(title);
            s.createRow(1).createCell(0).setCellValue(sub); s.getRow(1).getCell(0).setCellStyle(subtitle);
            s.createRow(2).createCell(0).setCellValue("Сформирован: " + DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").format(LocalDateTime.now(com.example.bygynal.config.TimeConfig.BISHKEK)));
            s.getRow(2).getCell(0).setCellStyle(subtitle);
            return 4;
        }

        int pairs(Sheet s, int r, Object[][] pairs) {
            for (Object[] p : pairs) {
                Row row = s.createRow(r++);
                Cell k = row.createCell(0); k.setCellValue((String) p[0]); k.setCellStyle(bold);
                put(row.createCell(1), p[1]);
            }
            return r;
        }

        void note(Sheet s, int r, String text) {
            Cell c = s.createRow(r).createCell(0); c.setCellValue(text); c.setCellStyle(note);
        }

        void header(Sheet s, String... names) {
            Row row = s.createRow(0); row.setHeightInPoints(30);
            for (int i = 0; i < names.length; i++) { Cell c = row.createCell(i); c.setCellValue(names[i]); c.setCellStyle(header); }
        }

        void row(Sheet s, int r, Object... values) {
            Row row = s.createRow(r);
            for (int i = 0; i < values.length; i++) put(row.createCell(i), values[i]);
        }

        private void put(Cell c, Object v) {
            if (v == null) { c.setCellStyle(text); return; }
            if (v instanceof BigDecimal d) { c.setCellValue(d.doubleValue()); c.setCellStyle(money); }
            else if (v instanceof Double d) { c.setCellValue(d); c.setCellStyle(percent); }
            else if (v instanceof Number n) { c.setCellValue(n.longValue()); c.setCellStyle(integer); }
            else if (v instanceof LocalDateTime t) { c.setCellValue(t); c.setCellStyle(dateTime); }
            else if (v instanceof LocalDate d) { c.setCellValue(d); c.setCellStyle(date); }
            else { c.setCellValue(v.toString()); c.setCellStyle(text); }
        }

        /** Строка «Итого» с формулами СУММ по указанным столбцам. */
        void totals(Sheet s, int r, int first, int count, int... columns) {
            Row row = s.createRow(r);
            Cell label = row.createCell(0); label.setCellValue("Итого"); label.setCellStyle(bold);
            int last = s.getRow(0).getLastCellNum();
            for (int i = 1; i < last; i++) row.createCell(i).setCellStyle(bold);
            for (int col : columns) {
                Cell c = row.getCell(col);
                if (count == 0) c.setCellValue(0);
                else {
                    String letter = org.apache.poi.ss.util.CellReference.convertNumToColString(col);
                    c.setCellFormula("SUM(" + letter + (first + 1) + ":" + letter + (first + count) + ")");
                }
                Cell sample = count == 0 ? null : s.getRow(first).getCell(col);
                c.setCellStyle(sample != null && sample.getCellStyle().getDataFormat() == money.getDataFormat() ? boldMoney : boldInteger);
            }
        }

        /** Строка «Итого» по сумме только тех строк, у которых в столбце статуса указано {@code status} (формула СУММЕСЛИ). */
        void successTotal(Sheet s, int r, int count, int statusCol, int sumCol, String status) {
            Row row = s.createRow(r);
            int last = s.getRow(0).getLastCellNum();
            for (int i = 0; i < last; i++) row.createCell(i).setCellStyle(bold);
            row.getCell(0).setCellValue("Итого (успешные)");
            Cell c = row.getCell(sumCol);
            if (count == 0) c.setCellValue(0);
            else {
                String st = org.apache.poi.ss.util.CellReference.convertNumToColString(statusCol);
                String sum = org.apache.poi.ss.util.CellReference.convertNumToColString(sumCol);
                c.setCellFormula("SUMIF(" + st + "2:" + st + (count + 1) + ",\"" + status + "\"," + sum + "2:" + sum + (count + 1) + ")");
            }
            c.setCellStyle(boldMoney);
        }

        /** Ширина столбцов, закреплённая шапка и фильтр. */
        void finish(Sheet s, int[] widths, int rows) {
            for (int i = 0; i < widths.length; i++) s.setColumnWidth(i, widths[i] * 256);
            s.createFreezePane(0, 1);
            if (rows > 0) s.setAutoFilter(new CellRangeAddress(0, rows, 0, widths.length - 1));
            printable(s);
        }

        /** Печать: альбомная ориентация, по ширине одной страницы, шапка повторяется на каждой странице. */
        static void printable(Sheet s) {
            s.setFitToPage(true);
            PrintSetup ps = s.getPrintSetup();
            ps.setLandscape(true); ps.setPaperSize(PrintSetup.A4_PAPERSIZE); ps.setFitWidth((short) 1); ps.setFitHeight((short) 0);
            s.setRepeatingRows(CellRangeAddress.valueOf("1:1"));
        }

        /** Столбчатая диаграмма проданных порций по дням рядом с таблицей «По дням». */
        void chart(Sheet s, int count) {
            var sheet = (org.apache.poi.xssf.usermodel.XSSFSheet) s;
            var drawing = sheet.createDrawingPatriarch();
            var anchor = drawing.createAnchor(0, 0, 0, 0, 5, 1, 15, 20);
            var chart = drawing.createChart(anchor);
            chart.setTitleText("Продано порций по дням");
            chart.setTitleOverlay(false);
            var x = chart.createCategoryAxis(org.apache.poi.xddf.usermodel.chart.AxisPosition.BOTTOM);
            var y = chart.createValueAxis(org.apache.poi.xddf.usermodel.chart.AxisPosition.LEFT);
            y.setCrosses(org.apache.poi.xddf.usermodel.chart.AxisCrosses.AUTO_ZERO);
            var days = org.apache.poi.xddf.usermodel.chart.XDDFDataSourcesFactory.fromNumericCellRange(sheet, new CellRangeAddress(1, count, 0, 0));
            var portions = org.apache.poi.xddf.usermodel.chart.XDDFDataSourcesFactory.fromNumericCellRange(sheet, new CellRangeAddress(1, count, 2, 2));
            var data = (org.apache.poi.xddf.usermodel.chart.XDDFBarChartData) chart.createData(org.apache.poi.xddf.usermodel.chart.ChartTypes.BAR, x, y);
            data.setBarDirection(org.apache.poi.xddf.usermodel.chart.BarDirection.COL);
            data.setVaryColors(false);
            var series = data.addSeries(days, portions);
            series.setTitle("Порций", null);
            // Цвет столбцов задан явно: без него часть программ (LibreOffice) рисует столбцы без заливки.
            var fill = new org.apache.poi.xddf.usermodel.XDDFSolidFillProperties(
                org.apache.poi.xddf.usermodel.XDDFColor.from(new byte[]{(byte) 0x2E, (byte) 0x7D, (byte) 0x32}));
            var shape = new org.apache.poi.xddf.usermodel.XDDFShapeProperties();
            shape.setFillProperties(fill);
            series.setShapeProperties(shape);
            chart.plot(data);
        }

        byte[] bytes() {
            wb.setForceFormulaRecalculation(true);
            try (ByteArrayOutputStream out = new ByteArrayOutputStream()) { wb.write(out); return out.toByteArray(); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        }

        @Override public void close() {
            try { wb.close(); } catch (IOException e) { throw new UncheckedIOException(e); }
        }
    }
}
