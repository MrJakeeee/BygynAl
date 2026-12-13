package com.example.bygynal.config;

import com.example.bygynal.auth.AuthService;
import com.example.bygynal.auth.UserAccount;
import com.example.bygynal.auth.Users;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

/**
 * Демо-данные для показа (включаются переменной DEMO_DATA=true, пароль демо-входов — DEMO_PASSWORD).
 *
 * Создаёт два заведения с сотрудниками, покупателя с историей полученных заказов, администратора и наборы с окнами выдачи
 * от текущего времени: сегодня, если заведение ещё открыто, и завтра вечером. При каждом запуске наборы
 * добавляются заново, только если у демо-заведений не осталось будущих наборов, — так данные всегда «свежие»,
 * а повторный запуск ничего не дублирует.
 */
@Component
@ConditionalOnProperty(name = "app.demo.enabled", havingValue = "true")
public class DemoData implements CommandLineRunner {
    private static final Logger log = LoggerFactory.getLogger(DemoData.class);

    static final UUID TANDYR = UUID.fromString("de300000-0000-4000-8000-000000000001");
    static final UUID NAVVAT = UUID.fromString("de300000-0000-4000-8000-000000000002");
    static final String TANDYR_SELLER = "tandyr@bugunal.test", NAVVAT_SELLER = "navvat@bugunal.test", BUYER = "buyer@bugunal.test", ADMIN = "admin@bugunal.test";
    static final LocalTime TANDYR_OPEN = LocalTime.of(7, 0), TANDYR_CLOSE = LocalTime.of(22, 0);
    static final LocalTime NAVVAT_OPEN = LocalTime.of(9, 0), NAVVAT_CLOSE = LocalTime.of(23, 0);

    private static final String BAKERY = "7b1f0c1e-0000-4000-8000-000000000001", MEALS = "7b1f0c1e-0000-4000-8000-000000000002",
        SOUPS = "7b1f0c1e-0000-4000-8000-000000000003", SALADS = "7b1f0c1e-0000-4000-8000-000000000004",
        PIZZA = "7b1f0c1e-0000-4000-8000-000000000005", DESSERTS = "7b1f0c1e-0000-4000-8000-000000000006",
        DRINKS = "7b1f0c1e-0000-4000-8000-000000000007";

    /** Набор: заведение, название, состав, аллергены, цены, порции, категория, фото. */
    record Item(UUID place, String title, String composition, String allergens, int original, int price, int portions,
                String category, String photo) {}

    static final List<Item> TODAY = List.of(
        new Item(TANDYR, "Самса из тандыра, 3 шт.", "3 самсы с говядиной и луком", "глютен", 360, 170, 6, BAKERY, "03-samsa.jpg"),
        new Item(NAVVAT, "Лагман на вечер", "Гуйру-лагман, порция 400 г", "глютен", 420, 210, 4, MEALS, "02-lagman.jpg"),
        new Item(NAVVAT, "Тыквенный крем-суп", "Суп 350 мл, гренки", "молоко, глютен", 300, 150, 3, SOUPS, "12-pumpkin-soup.jpg"),
        new Item(TANDYR, "Синнабоны с корицей", "2 булочки с корицей и сливочным кремом", "глютен, молоко, яйца", 320, 140, 5, BAKERY, "11-cinnamon-roll.jpg"),
        new Item(NAVVAT, "Салат «Цезарь» с курицей", "Салат 250 г", "молоко, яйца, рыба", 380, 190, 2, SALADS, "07-caesar-salad.jpg"));
    static final List<Item> TOMORROW = List.of(
        new Item(TANDYR, "Хлеб на закваске", "1 буханка, 700 г", "глютен", 220, 110, 8, BAKERY, "13-sourdough.jpg"),
        new Item(NAVVAT, "Пицца «Маргарита»", "Пицца 30 см", "глютен, молоко", 560, 280, 3, PIZZA, "09-margherita-pizza.jpg"),
        new Item(NAVVAT, "Чизкейк, 2 кусочка", "Нью-Йорк чизкейк, 2 × 120 г", "молоко, яйца, глютен", 400, 180, 4, DESSERTS, "08-cheesecake.jpg"),
        new Item(TANDYR, "Панини с курицей", "2 панини с курицей и сыром", "глютен, молоко", 440, 220, 4, BAKERY, "01-panini.jpg"),
        new Item(NAVVAT, "Клубничный смузи", "Смузи 400 мл", "молоко", 250, 120, 5, DRINKS, "15-strawberry-smoothie.jpg"));

    private final JdbcTemplate jdbc;
    private final Users users;
    private final AuthService auth;
    private final Clock clock;
    private final String password;

    public DemoData(JdbcTemplate jdbc, Users users, AuthService auth, Clock clock, @Value("${app.demo.password:}") String password) {
        this.jdbc = jdbc; this.users = users; this.auth = auth; this.clock = clock; this.password = password;
    }

    @Override
    @Transactional
    public void run(String... args) {
        if (password == null || password.length() < 8 || !password.matches("(?s)(?=.*\\p{L})(?=.*[0-9]).*"))
            throw new IllegalStateException("DEMO_PASSWORD: не короче 8 символов, буквы и цифры");
        place(TANDYR, "Пекарня «Тандыр»", "Пекарня", "ул. Киевская, 95", "+996 555 34 88 12", TANDYR_OPEN, TANDYR_CLOSE,
            "Тандырная выпечка и хлеб на закваске. Вечером отдаём остатки дня со скидкой.");
        place(NAVVAT, "Кафе «Навват»", "Кафе", "пр. Чуй, 120", "+996 700 12 34 56", NAVVAT_OPEN, NAVVAT_CLOSE,
            "Узбекская и европейская кухня. Ужин со скидкой — за час до закрытия.");
        Map<UUID, UUID> staff = Map.of(TANDYR, account(TANDYR_SELLER, "Айгерим (Тандыр)", "SELLER", TANDYR).id,
            NAVVAT, account(NAVVAT_SELLER, "Бакыт (Навват)", "SELLER", NAVVAT).id);
        UserAccount buyer = account(BUYER, "Данияр", "USER", null);
        account(ADMIN, "Администратор", "ADMIN", null);

        LocalDateTime current = LocalDateTime.now(clock);
        Integer upcoming = jdbc.queryForObject("""
            select count(*) from offers where establishment_id in (?, ?) and withdrawn = false
               and (pickup_date > ? or (pickup_date = ? and pickup_end > ?))""",
            Integer.class, TANDYR, NAVVAT, current.toLocalDate(), current.toLocalDate(), current.toLocalTime());
        if (upcoming != null && upcoming > 0) {
            log.info("Демо-данные уже есть: будущих наборов {}", upcoming);
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        int created = 0;
        // Сегодня: окна по 2 часа, первое — через час (но не раньше открытия), следующие — с шагом в полчаса.
        LocalTime first = roundUp(now.toLocalTime().plusHours(1));
        for (int i = 0; i < TODAY.size() && first.isAfter(now.toLocalTime()); i++) {
            Item item = TODAY.get(i);
            LocalTime open = item.place().equals(TANDYR) ? TANDYR_OPEN : NAVVAT_OPEN;
            LocalTime close = item.place().equals(TANDYR) ? TANDYR_CLOSE : NAVVAT_CLOSE;
            // Не раньше открытия: ночью «сегодняшние» наборы начинаются с утра.
            LocalTime start = (first.isBefore(open) ? open : first).plusMinutes(30L * i), end = start.plusHours(2);
            if (end.isAfter(close) || end.isBefore(start)) continue; // заведение уже закрывается
            offer(item, now.toLocalDate(), start, end); created++;
        }
        // Завтра вечером — продажа остатков, как обычно.
        for (int i = 0; i < TOMORROW.size(); i++) {
            LocalTime start = LocalTime.of(18, 0).plusMinutes(30L * i);
            offer(TOMORROW.get(i), now.toLocalDate().plusDays(1), start, start.plusHours(2)); created++;
        }
        history(buyer.id, staff, now);
        log.info("Демо-данные созданы: наборов {}. Входы: {}, {}, {}, {} (пароль — DEMO_PASSWORD)", created, TANDYR_SELLER, NAVVAT_SELLER, BUYER, ADMIN);
    }

    private void place(UUID id, String name, String type, String address, String phone, LocalTime open, LocalTime close, String description) {
        String hours = open + "–" + close;
        int changed = jdbc.update("update establishments set opening_hours = ? where id = ?", hours, id);
        if (changed == 0)
            jdbc.update("insert into establishments (id, name, place_type, address, phone, opening_hours, description) values (?, ?, ?, ?, ?, ?, ?)",
                id, name, type, address, phone, hours, description);
    }

    private UserAccount account(String email, String name, String role, UUID establishmentId) {
        return users.findByEmail(email).orElseGet(() -> {
            UserAccount u = new UserAccount();
            u.email = email; u.name = name; u.phone = "+996 700 00 00 00"; u.role = role; u.establishmentId = establishmentId;
            u.passwordHash = auth.hashPassword(password);
            return users.saveAndFlush(u);
        });
    }

    private UUID offer(Item item, LocalDate day, LocalTime start, LocalTime end) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into offers (id, establishment_id, title, composition, allergens, original_price, price,
              total_portions, remaining, pickup_date, pickup_start, pickup_end, withdrawn, created_at, category_id)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, false, ?, ?::uuid)""",
            id, item.place(), item.title(), item.composition(), item.allergens(), item.original(), item.price(),
            item.portions(), item.portions(), day, start, end, Timestamp.from(clock.instant()), item.category());
        UUID image = UUID.randomUUID();
        jdbc.update("insert into images (id, content_type, data, created_at) values (?, 'image/jpeg', ?, ?)",
            image, photo(item.photo()), Timestamp.from(clock.instant()));
        jdbc.update("insert into offer_photos (offer_id, sort_order, image_id) values (?, 1, ?)", id, image);
        return id;
    }

    /** Вчерашние полученные заказы покупателя: для блока «Ваш вклад», статистики заведения и отчётов. */
    private void history(UUID buyerId, Map<UUID, UUID> staff, LocalDateTime now) {
        Integer existing = jdbc.queryForObject("select count(*) from orders where buyer_id = ?", Integer.class, buyerId);
        if (existing != null && existing > 0) return;
        LocalDate yesterday = now.toLocalDate().minusDays(1);
        for (Item item : List.of(TOMORROW.get(0), TODAY.get(1))) {
            UUID offer = offer(item, yesterday, LocalTime.of(19, 0), LocalTime.of(21, 0));
            jdbc.update("update offers set remaining = remaining - 1 where id = ?", offer);
            Instant paid = yesterday.atTime(15, 0).atZone(TimeConfig.BISHKEK).toInstant();
            Instant issued = yesterday.atTime(19, 30).atZone(TimeConfig.BISHKEK).toInstant();
            UUID order = UUID.randomUUID();
            long number = jdbc.queryForObject("select nextval('order_numbers')", Long.class);
            jdbc.update("""
                insert into orders (id, order_number, offer_id, buyer_id, quantity, status, amount, pickup_code, reserved_until,
                  paid_at, issued_at, issued_by, refund_status, created_at)
                values (?, ?, ?, ?, 1, 'ISSUED', ?, ?, ?, ?, ?, ?, 'NONE', ?)""",
                order, number, offer, buyerId, BigDecimal.valueOf(item.price()), String.format(Locale.ROOT, "%06d", 100000 + number % 900000),
                Timestamp.from(paid.plusSeconds(180)), Timestamp.from(paid), Timestamp.from(issued), staff.get(item.place()), Timestamp.from(paid));
            jdbc.update("""
                insert into payments (id, order_id, provider_payment_id, kind, amount, status, created_at, finished_at)
                values (?, ?, ?, 'PAYMENT', ?, 'SUCCEEDED', ?, ?)""",
                UUID.randomUUID(), order, "demo-" + order, BigDecimal.valueOf(item.price()), Timestamp.from(paid), Timestamp.from(paid));
        }
    }

    private static byte[] photo(String name) {
        try { return new ClassPathResource("demo/offers/" + name).getContentAsByteArray(); }
        catch (IOException e) { throw new IllegalStateException("Нет демо-фото " + name, e); }
    }

    /** Время, округлённое вверх до получаса. */
    static LocalTime roundUp(LocalTime t) {
        int minutes = t.getHour() * 60 + t.getMinute();
        int rounded = (minutes + 29) / 30 * 30;
        return rounded >= 24 * 60 ? LocalTime.MIDNIGHT : LocalTime.of(rounded / 60, rounded % 60);
    }
}
