package com.example.bygynal.config;

import com.example.bygynal.auth.Challenges;
import com.example.bygynal.auth.Users;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {"app.demo.enabled=true", "app.demo.password=Demo12345"})
class DemoDataTests {
    @Autowired DemoData demo; @Autowired JdbcTemplate jdbc; @Autowired Users users; @Autowired Challenges challenges;

    @BeforeEach @AfterEach void clean() {
        for (String t : List.of("code_attempts", "email_outbox", "payments", "orders", "offer_photos", "offers", "admin_audit")) jdbc.update("delete from " + t);
        challenges.deleteAll(); users.deleteAll(); jdbc.update("delete from establishments"); jdbc.update("delete from images");
    }

    @Test void createsAccountsOffersAndHistoryOnce() {
        demo.run();
        assertEquals("SELLER", users.findByEmail(DemoData.TANDYR_SELLER).orElseThrow().role);
        assertEquals("USER", users.findByEmail(DemoData.BUYER).orElseThrow().role);
        LocalDate tomorrow = LocalDate.now(ZoneId.of("Asia/Bishkek")).plusDays(1);
        assertEquals(DemoData.TOMORROW.size(), jdbc.queryForObject("select count(*) from offers where pickup_date = ?", Integer.class, tomorrow));
        // У каждого набора фото и окно выдачи не длиннее 4 часов.
        assertEquals(0, jdbc.queryForObject("select count(*) from offers o where not exists (select 1 from offer_photos p where p.offer_id = o.id)", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from offers where pickup_end - pickup_start > interval '4 hours'", Integer.class));
        // Окна — в часы работы заведений.
        assertEquals(0, jdbc.queryForObject("""
            select count(*) from offers where (establishment_id = ? and (pickup_start < '07:00' or pickup_end > '22:00'))
                                           or (establishment_id = ? and (pickup_start < '09:00' or pickup_end > '23:00'))""",
            Integer.class, DemoData.TANDYR, DemoData.NAVVAT));
        assertEquals(2, jdbc.queryForObject("select count(*) from orders where status = 'ISSUED'", Integer.class));
        int offers = jdbc.queryForObject("select count(*) from offers", Integer.class);

        demo.run(); // повторный запуск ничего не дублирует
        assertEquals(offers, jdbc.queryForObject("select count(*) from offers", Integer.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from establishments", Integer.class));
    }

    @Test void demoPasswordIsRequired() {
        var noPassword = new DemoData(jdbc, users, null, java.time.Clock.systemUTC(), "");
        assertThrows(IllegalStateException.class, noPassword::run);
    }
}
