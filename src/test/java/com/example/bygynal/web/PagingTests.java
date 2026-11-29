package com.example.bygynal.web;

import com.example.bygynal.auth.Challenges;
import com.example.bygynal.auth.UserAccount;
import com.example.bygynal.auth.Users;
import com.example.bygynal.common.PageResult;
import com.example.bygynal.config.SecurityConfig;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Постраничный вывод: каталог по 12 наборов, списки администратора по 20 строк, фильтры сохраняются при переходе. */
@SpringBootTest @AutoConfigureMockMvc
class PagingTests {
    @Autowired MockMvc mvc; @Autowired Users users; @Autowired Challenges challenges; @Autowired JdbcTemplate jdbc;

    @BeforeEach @AfterEach void clean() {
        for (String t : List.of("code_attempts", "email_outbox", "payments", "orders", "offer_photos", "offers", "admin_audit")) jdbc.update("delete from " + t);
        challenges.deleteAll(); users.deleteAll(); jdbc.update("delete from establishments");
    }

    RequestPostProcessor as(UserAccount u) {
        return authentication(new UsernamePasswordAuthenticationToken(new SecurityConfig.Principal(u.id, u.sessionVersion), null,
            List.of(new SimpleGrantedAuthority("ROLE_" + u.role))));
    }

    UserAccount user(String role, String email, String name) {
        var u = new UserAccount(); u.name = name; u.email = email; u.phone = "+996700123456"; u.passwordHash = "x"; u.role = role;
        return users.saveAndFlush(u);
    }

    void offers(int count) {
        UUID place = UUID.randomUUID();
        jdbc.update("insert into establishments (id, name, address, opening_hours) values (?, 'Пекарня «Тандыр»', 'ул. Киевская, 95', '08:00–22:00')", place);
        LocalDate day = LocalDate.now(ZoneId.of("Asia/Bishkek")).plusDays(1);
        for (int i = 1; i <= count; i++)
            jdbc.update("""
                insert into offers (id, establishment_id, title, composition, original_price, price, total_portions, remaining,
                  pickup_date, pickup_start, pickup_end, category_id)
                values (?, ?, ?, 'хлеб', 500, ?, 5, 5, ?, '08:00', '22:00', '7b1f0c1e-0000-4000-8000-000000000001')""",
                UUID.randomUUID(), place, String.format("Набор %02d", i), 100 + i, day);
    }

    @Test void pageNumbersAndBounds() {
        var p = PageResult.of(5, 20, 87, (limit, offset) -> List.of(offset));
        assertEquals(5, p.page()); assertEquals(5, p.totalPages()); assertEquals(81, p.from()); assertEquals(87, p.to());
        assertEquals(List.of(80), p.items(), "смещение последней страницы");
        assertEquals(List.of(1, 0, 4, 5), p.numbers());
        assertEquals(1, PageResult.of(-3, 20, 87, (l, o) -> List.of()).page());
        assertEquals(5, PageResult.of(99, 20, 87, (l, o) -> List.of()).page(), "номер за пределами — последняя страница");
        var empty = PageResult.of(1, 20, 0, (l, o) -> { throw new AssertionError("пустой список не запрашивается"); });
        assertTrue(empty.isEmpty()); assertEquals(1, empty.totalPages()); assertEquals(0, empty.from());
    }

    @Test void catalogShowsTwelvePerPageAndKeepsFilters() throws Exception {
        offers(15);
        mvc.perform(get("/").param("sort", "price")).andExpect(status().isOk())
            .andExpect(content().string(containsString("Показано 1–12 из 15")))
            .andExpect(content().string(containsString("Набор 01"))).andExpect(content().string(not(containsString("Набор 13"))))
            // Ссылка на следующую страницу сохраняет сортировку и ведёт к каталогу.
            .andExpect(content().string(containsString("href=\"/?sort=price&amp;page=2#catalog\"")));
        mvc.perform(get("/").param("sort", "price").param("page", "2")).andExpect(status().isOk())
            .andExpect(content().string(containsString("Показано 13–15 из 15")))
            .andExpect(content().string(containsString("Набор 15"))).andExpect(content().string(not(containsString("Набор 01<"))))
            // Блоки главной («Успей забрать», «Лучшая скидка») — только на первой странице.
            .andExpect(content().string(not(containsString("Лучшая скидка дня"))));
        mvc.perform(get("/").param("page", "99")).andExpect(status().isOk()).andExpect(content().string(containsString("Показано 13–15 из 15")));
        mvc.perform(get("/").param("page", "abc")).andExpect(status().isBadRequest());
    }

    @Test void adminUsersArePagedByTwentyWithSearch() throws Exception {
        var admin = user("ADMIN", "admin@gmail.com", "Администратор");
        for (int i = 1; i <= 24; i++) user("USER", "buyer" + i + "@gmail.com", String.format("Покупатель %02d", i));
        mvc.perform(get("/admin").with(as(admin))).andExpect(status().isOk()).andExpect(content().string(containsString("Показано 1–20 из 25")));
        mvc.perform(get("/admin").with(as(admin)).param("page", "2")).andExpect(status().isOk())
            .andExpect(content().string(containsString("Показано 21–25 из 25"))).andExpect(content().string(containsString("Покупатель 24")));
        mvc.perform(get("/admin").with(as(admin)).param("q", "покупатель 1")).andExpect(status().isOk())
            .andExpect(content().string(containsString("Показано 1–10 из 10")));
        for (String path : List.of("/admin/establishments", "/admin/offers", "/admin/payments", "/admin/audit", "/admin/categories"))
            mvc.perform(get(path).with(as(admin)).param("page", "3")).andExpect(status().isOk());
    }
}
