package com.example.bygynal.category;

import com.example.bygynal.auth.Challenges;
import com.example.bygynal.auth.UserAccount;
import com.example.bygynal.auth.Users;
import com.example.bygynal.config.SecurityConfig;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Категории наборов: управление администратором, выбор сотрудником, фильтр каталога. */
@SpringBootTest @AutoConfigureMockMvc
class CategoryTests {
    static final String BAKERY = "7b1f0c1e-0000-4000-8000-000000000001", SOUPS = "7b1f0c1e-0000-4000-8000-000000000003";
    static final LocalDate TOMORROW = LocalDate.now(ZoneId.of("Asia/Bishkek")).plusDays(1);

    @Autowired MockMvc mvc; @Autowired Users users; @Autowired Challenges challenges; @Autowired JdbcTemplate jdbc;
    UserAccount admin, seller, buyer;

    @BeforeEach void setUp() {
        clean();
        admin = account("ADMIN", "admin@gmail.com"); seller = account("SELLER", "seller@gmail.com"); buyer = account("USER", "buyer@gmail.com");
    }

    @AfterEach void clean() {
        for (String t : List.of("code_attempts", "email_outbox", "payments", "orders", "offer_photos", "offers", "admin_audit")) jdbc.update("delete from " + t);
        challenges.deleteAll(); users.deleteAll(); jdbc.update("delete from establishments");
        // Категории из миграции V7 возвращаются в исходное состояние, добавленные тестом удаляются.
        jdbc.update("delete from categories where name not in ('Выпечка', 'Готовые блюда', 'Супы', 'Салаты', 'Пицца и паста', 'Десерты', 'Напитки', 'Другое')");
        jdbc.update("update categories set active = true");
    }

    UserAccount account(String role, String email) {
        var u = new UserAccount(); u.name = "Айбек"; u.email = email; u.phone = "+996700123456"; u.passwordHash = "x"; u.role = role;
        if (role.equals("SELLER")) {
            u.establishmentId = UUID.randomUUID();
            jdbc.update("insert into establishments (id, name, address, opening_hours) values (?, ?, ?, ?)", u.establishmentId, "Пекарня «Тандыр»", "ул. Киевская, 95", "08:00–22:00");
        }
        return users.saveAndFlush(u);
    }

    RequestPostProcessor as(UserAccount u) {
        return authentication(new UsernamePasswordAuthenticationToken(new SecurityConfig.Principal(u.id, u.sessionVersion), null,
            List.of(new SimpleGrantedAuthority("ROLE_" + u.role))));
    }

    UUID create(String name, String icon) throws Exception {
        String body = mvc.perform(post("/api/admin/categories").with(as(admin)).with(csrf()).contentType("application/json")
                .content("{\"name\":\"" + name + "\",\"icon\":\"" + icon + "\"}"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(body.replaceAll(".*\"id\":\"([^\"]+)\".*", "$1"));
    }

    void offer(String title, String category) {
        jdbc.update("""
            insert into offers (id, establishment_id, title, composition, original_price, price, total_portions, remaining,
              pickup_date, pickup_start, pickup_end, category_id)
            values (?, ?, ?, 'состав', 500, 250, 5, 5, ?, '08:00', '22:00', ?)""", UUID.randomUUID(), seller.establishmentId, title, TOMORROW, UUID.fromString(category));
    }

    @Test void adminManagesCategoriesAndEveryChangeIsAudited() throws Exception {
        UUID id = create("Шашлык", "meat");
        assertEquals(1, jdbc.queryForObject("select count(*) from categories where name = 'Шашлык' and active = true", Integer.class));
        // Название уникально без учёта регистра, иконка — только из списка, название обязательно.
        mvc.perform(post("/api/admin/categories").with(as(admin)).with(csrf()).contentType("application/json").content("{\"name\":\"шашлык\",\"icon\":\"meat\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("Категория с таким названием уже есть"));
        mvc.perform(post("/api/admin/categories").with(as(admin)).with(csrf()).contentType("application/json").content("{\"name\":\"Плов\",\"icon\":\"rocket\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("Выберите иконку из списка"));
        mvc.perform(post("/api/admin/categories").with(as(admin)).with(csrf()).contentType("application/json").content("{\"name\":\"  \",\"icon\":\"meat\"}"))
            .andExpect(status().isBadRequest());

        mvc.perform(patch("/api/admin/categories/" + id).with(as(admin)).with(csrf()).contentType("application/json")
                .content("{\"name\":\"Шашлык и гриль\",\"icon\":\"chicken\",\"sortOrder\":5}")).andExpect(status().isOk());
        var row = jdbc.queryForMap("select name, icon, sort_order from categories where id = ?", id);
        assertEquals("Шашлык и гриль", row.get("name")); assertEquals("chicken", row.get("icon")); assertEquals(5, ((Number) row.get("sort_order")).intValue());

        mvc.perform(post("/api/admin/categories/" + id + "/active").with(as(admin)).with(csrf()).contentType("application/json").content("{\"active\":false}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.message").value("Категория скрыта"));
        mvc.perform(delete("/api/admin/categories/" + id).with(as(admin)).with(csrf())).andExpect(status().isOk());
        assertEquals(0, jdbc.queryForObject("select count(*) from categories where id = ?", Integer.class, id));

        assertEquals(Set.of("CREATE_CATEGORY", "UPDATE_CATEGORY", "HIDE_CATEGORY", "DELETE_CATEGORY"),
            new HashSet<>(jdbc.queryForList("select action from admin_audit where target_id = ?", String.class, id)));
        mvc.perform(get("/admin/categories").with(as(admin))).andExpect(status().isOk()).andExpect(content().string(containsString("Выпечка")));
    }

    @Test void categoryWithOffersCanOnlyBeHidden() throws Exception {
        offer("Борщ", SOUPS);
        mvc.perform(delete("/api/admin/categories/" + SOUPS).with(as(admin)).with(csrf()))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("В категории есть наборы. Её можно только скрыть"));
        mvc.perform(post("/api/admin/categories/" + SOUPS + "/active").with(as(admin)).with(csrf()).contentType("application/json").content("{\"active\":false}"))
            .andExpect(status().isOk());
        // Скрытая категория пропадает из фильтра каталога, но набор в ней остаётся на витрине.
        mvc.perform(get("/")).andExpect(status().isOk()).andExpect(content().string(containsString("Борщ")))
            .andExpect(content().string(not(containsString("value=\"" + SOUPS + "\""))));
        // Новый набор в скрытую категорию разместить нельзя.
        var b = multipart("/api/seller/offers").file(new MockMultipartFile("photos", "p.png", "image/png", new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0}));
        Map.of("title", "Суп дня", "composition", "суп", "originalPrice", "400", "price", "200", "portions", "3",
            "pickupDate", TOMORROW.toString(), "pickupStart", "19:00", "pickupEnd", "21:00", "categoryId", SOUPS).forEach(b::param);
        mvc.perform(b.with(as(seller)).with(csrf())).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("Эта категория больше недоступна. Выберите другую"));
    }

    @Test void catalogFiltersByCategoryAndOnlyAdminManagesCategories() throws Exception {
        offer("Самса с тыквой", BAKERY);
        offer("Шорпо", SOUPS);
        mvc.perform(get("/").param("category", SOUPS)).andExpect(status().isOk())
            .andExpect(content().string(containsString("Шорпо"))).andExpect(content().string(not(containsString("Самса с тыквой"))));
        mvc.perform(get("/").param("category", "не-uuid")).andExpect(status().isOk()).andExpect(content().string(containsString("Самса с тыквой")));
        mvc.perform(get("/api/catalog").param("category", BAKERY)).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].title").value("Самса с тыквой"));
        for (UserAccount u : List.of(seller, buyer)) {
            mvc.perform(post("/api/admin/categories").with(as(u)).with(csrf()).contentType("application/json").content("{\"name\":\"X\",\"icon\":\"box\"}"))
                .andExpect(status().isForbidden());
            mvc.perform(get("/admin/categories").with(as(u))).andExpect(status().isForbidden());
        }
    }
}
