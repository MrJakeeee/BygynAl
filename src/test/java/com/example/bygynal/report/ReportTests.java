package com.example.bygynal.report;

import com.example.bygynal.auth.Challenges;
import com.example.bygynal.auth.UserAccount;
import com.example.bygynal.auth.Users;
import com.example.bygynal.config.SecurityConfig;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import java.io.ByteArrayInputStream;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Отчёты Excel: заведения (только своё), сервиса и реестр платежей (только администратор). */
@SpringBootTest @AutoConfigureMockMvc
class ReportTests {
    static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Bishkek"));
    @Autowired MockMvc mvc; @Autowired Users users; @Autowired Challenges challenges; @Autowired JdbcTemplate jdbc;
    UserAccount admin, seller, otherSeller, buyer;
    long number = 5000;

    @BeforeEach void setUp() {
        clean();
        admin = account("ADMIN", "admin@gmail.com", null);
        seller = account("SELLER", "seller@gmail.com", place("Пекарня «Тандыр»"));
        otherSeller = account("SELLER", "other@gmail.com", place("Кафе «Навват»"));
        buyer = account("USER", "buyer@gmail.com", null);
        UUID bread = offer(seller.establishmentId, "Набор выпечки", "7b1f0c1e-0000-4000-8000-000000000001");
        UUID soup = offer(otherSeller.establishmentId, "Суп дня", "7b1f0c1e-0000-4000-8000-000000000003");
        UUID issued = order(bread, 2, "ISSUED", "500.00", "NONE");
        order(bread, 1, "EXPIRED", "250.00", "NONE");
        UUID cancelled = order(bread, 1, "CANCELLED", "250.00", "REFUNDED");
        UUID failed = order(soup, 1, "CANCELLED", "250.00", "FAILED");
        payment(issued, "PAYMENT", "SUCCEEDED", "500.00");
        payment(cancelled, "PAYMENT", "SUCCEEDED", "250.00");
        payment(cancelled, "REFUND", "SUCCEEDED", "250.00");
        payment(failed, "PAYMENT", "SUCCEEDED", "250.00");
        payment(failed, "REFUND", "FAILED", "250.00");
    }

    @AfterEach void clean() {
        for (String t : List.of("code_attempts", "email_outbox", "payments", "orders", "offer_photos", "offers", "admin_audit")) jdbc.update("delete from " + t);
        challenges.deleteAll(); users.deleteAll(); jdbc.update("delete from establishments");
    }

    UUID place(String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into establishments (id, name, address, place_type, opening_hours) values (?, ?, 'Бишкек', 'Пекарня', '08:00–22:00')", id, name);
        return id;
    }

    UserAccount account(String role, String email, UUID place) {
        var u = new UserAccount(); u.name = "Айжан"; u.email = email; u.phone = "+996700123456"; u.passwordHash = "x"; u.role = role; u.establishmentId = place;
        return users.saveAndFlush(u);
    }

    UUID offer(UUID place, String title, String category) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into offers (id, establishment_id, title, composition, original_price, price, total_portions, remaining,
              pickup_date, pickup_start, pickup_end, category_id)
            values (?, ?, ?, 'состав', 500, 250, 10, 5, ?, '08:00', '22:00', ?)""", id, place, title, TODAY, UUID.fromString(category));
        return id;
    }

    UUID order(UUID offer, int quantity, String status, String amount, String refund) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
            insert into orders (id, order_number, offer_id, buyer_id, quantity, status, amount, reserved_until, refund_status, created_at, paid_at, issued_at, issued_by)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", id, ++number, offer, buyer.id, quantity, status, new java.math.BigDecimal(amount), now, refund, now, now,
            "ISSUED".equals(status) ? now : null, "ISSUED".equals(status) ? seller.id : null);
        return id;
    }

    void payment(UUID order, String kind, String status, String amount) {
        jdbc.update("insert into payments (id, order_id, provider_payment_id, kind, amount, status, created_at) values (?, ?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), order, kind + "-" + UUID.randomUUID(), kind, new java.math.BigDecimal(amount), status, Timestamp.from(Instant.now()));
    }

    RequestPostProcessor as(UserAccount u) {
        return authentication(new UsernamePasswordAuthenticationToken(new SecurityConfig.Principal(u.id, u.sessionVersion), null,
            List.of(new SimpleGrantedAuthority("ROLE_" + u.role))));
    }

    Workbook download(String path, UserAccount u) throws Exception {
        byte[] body = mvc.perform(get(path).with(as(u)))
            .andExpect(status().isOk())
            .andExpect(content().contentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
            .andExpect(header().string("Content-Disposition", allOf(startsWith("attachment"), containsString(".xlsx"))))
            .andReturn().getResponse().getContentAsByteArray();
        Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(body));
        wb.getCreationHelper().createFormulaEvaluator().evaluateAll();
        return wb;
    }

    /** Значение ячейки справа от подписи на листе «Итоги». */
    static double value(Sheet s, String label) {
        for (Row r : s) if (r.getCell(0) != null && label.equals(r.getCell(0).getStringCellValue())) return r.getCell(1).getNumericCellValue();
        throw new AssertionError("нет строки " + label);
    }

    static double total(Sheet s, int column) {
        Row last = null;
        for (Row r : s) if (r.getCell(0) != null && r.getCell(0).getCellType() == CellType.STRING && r.getCell(0).getStringCellValue().startsWith("Итого")) last = r;
        assertNotNull(last, "нет строки «Итого»");
        FormulaEvaluator ev = s.getWorkbook().getCreationHelper().createFormulaEvaluator();
        return ev.evaluate(last.getCell(column)).getNumberValue();
    }

    @Test void establishmentReportContainsOnlyOwnSalesAndFormulaTotals() throws Exception {
        try (Workbook wb = download("/seller/report.xlsx", seller)) {
            assertEquals(List.of("Итоги", "По дням", "По наборам", "По категориям", "Заказы"),
                List.of(wb.getSheetName(0), wb.getSheetName(1), wb.getSheetName(2), wb.getSheetName(3), wb.getSheetName(4)));
            Sheet sum = wb.getSheet("Итоги");
            assertTrue(sum.getRow(0).getCell(0).getStringCellValue().contains("Пекарня «Тандыр»"));
            assertEquals(3, value(sum, "Продано порций"), "выданный (2) и не забранный (1); отменённый не считается");
            assertEquals(2, value(sum, "Выдано порций"));
            assertEquals(750, value(sum, "Выручка, сом"));
            assertEquals(0.5, value(sum, "Доля неявок"), 0.001);
            assertEquals(3, total(wb.getSheet("По дням"), 2), "итог по дням — формула суммы порций");
            assertEquals(750, total(wb.getSheet("По наборам"), 8));
            Sheet orders = wb.getSheet("Заказы");
            assertEquals(3, orders.getLastRowNum(), "три заказа заведения; заказ другого заведения не попадает");
            Set<String> statuses = new HashSet<>();
            for (int i = 1; i <= 3; i++) statuses.add(orders.getRow(i).getCell(6).getStringCellValue());
            assertEquals(Set.of("Заказ выдан", "Время получения истекло", "Отменен"), statuses);
            assertEquals("Выпечка", wb.getSheet("По категориям").getRow(1).getCell(0).getStringCellValue());
        }
    }

    @Test void serviceReportAndPaymentRegisterForAdmin() throws Exception {
        try (Workbook wb = download("/admin/reports/service.xlsx?from=" + TODAY.minusDays(6) + "&to=" + TODAY, admin)) {
            Sheet sum = wb.getSheet("Итоги");
            assertEquals(2, value(sum, "Спасено порций (выдано)"));
            assertEquals(750, value(sum, "Оборот за вычетом возвратов, сом"), "1000 оплачено − 250 возвращено; неудачный возврат не вычитается");
            assertEquals(1, value(sum, "Ошибок возврата"));
            assertEquals(3, wb.getSheet("По заведениям").getLastRowNum(), "шапка, два заведения и строка итогов");
            assertEquals(8, wb.getSheet("По дням").getLastRowNum(), "шапка, семь дней и строка итогов");
        }
        try (Workbook wb = download("/admin/reports/payments.xlsx", admin)) {
            Sheet s = wb.getSheet("Платежи");
            assertEquals("Итого (успешные)", s.getRow(6).getCell(0).getStringCellValue(), "пять операций и строка итогов");
            assertEquals(750, total(s, 3), 0.001, "1000 успешных оплат − 250 выполненный возврат; неудачный возврат не учитывается");
        }
    }

    @Test void reportsAreAvailableOnlyToTheirRoles() throws Exception {
        mvc.perform(get("/seller/report.xlsx").with(as(buyer))).andExpect(status().isForbidden());
        mvc.perform(get("/seller/report.xlsx").with(as(admin))).andExpect(status().isForbidden());
        for (String path : List.of("/admin/reports/service.xlsx", "/admin/reports/payments.xlsx")) {
            mvc.perform(get(path).with(as(seller))).andExpect(status().isForbidden());
            mvc.perform(get(path).with(as(buyer))).andExpect(status().isForbidden());
            mvc.perform(get(path)).andExpect(status().is3xxRedirection());
        }
        // Период длиннее года отклоняется.
        mvc.perform(get("/admin/reports/service.xlsx").with(as(admin)).param("from", TODAY.minusYears(2).toString()).param("to", TODAY.toString()))
            .andExpect(status().isBadRequest());
        // Кнопки отчётов есть в кабинете и в статистике администратора.
        mvc.perform(get("/seller").with(as(seller))).andExpect(content().string(containsString("/seller/report.xlsx")));
        mvc.perform(get("/admin/stats").with(as(admin))).andExpect(content().string(containsString("/admin/reports/service.xlsx")));
    }
}
