package com.example.bygynal.order;

import com.example.bygynal.auth.Challenges;
import com.example.bygynal.auth.UserAccount;
import com.example.bygynal.auth.Users;
import com.example.bygynal.common.ApiError;
import com.example.bygynal.config.SecurityConfig;
import com.example.bygynal.config.TimeConfig;
import com.example.bygynal.notification.Mailer;
import com.example.bygynal.payment.Payments;
import com.example.bygynal.payment.TrainingPaymentGateway;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Ключевые сценарии заказов (ТЗ 5.4.3): бронирование при одновременных запросах, подтверждение оплаты
 * и повторное подтверждение, выдача по коду, отмена и возврат, планировщик, доступ по ролям.
 * Время задаётся тестовыми часами: «сегодня» — 01.12.2026, заведение работает 08:00–22:00.
 */
@SpringBootTest @AutoConfigureMockMvc @Import(OrderTests.Clocks.class)
class OrderTests {
    static final LocalDate DAY = LocalDate.of(2026, 12, 1);

    /** Часы, которые тест переставляет вручную. */
    static class TestClock extends Clock {
        volatile Instant now = DAY.atTime(12, 0).atZone(TimeConfig.BISHKEK).toInstant();
        void at(int hour, int minute) { now = DAY.atTime(hour, minute).atZone(TimeConfig.BISHKEK).toInstant(); }
        void plusMinutes(long minutes) { now = now.plusSeconds(minutes * 60); }
        @Override public ZoneId getZone() { return TimeConfig.BISHKEK; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @TestConfiguration
    static class Clocks {
        @Bean @Primary TestClock testClock() { return new TestClock(); }
    }

    @Autowired MockMvc mvc; @Autowired JdbcTemplate jdbc; @Autowired Users users; @Autowired Challenges challenges;
    @Autowired TestClock clock; @Autowired Orders orders; @Autowired Payments payments; @Autowired OrderJobs jobs;
    @Autowired TrainingPaymentGateway gateway; @Autowired Mailer mailer;
    @MockBean JavaMailSender mail;

    UserAccount seller, otherSeller, admin;
    UUID place, offer;

    @BeforeEach void setUp() {
        clean();
        when(mail.createMimeMessage()).thenAnswer(inv -> new MimeMessage(Session.getInstance(new Properties())));
        clock.at(12, 0);
        place = establishment("Пекарня «Тандыр»");
        seller = user("SELLER", "seller@gmail.com", place);
        otherSeller = user("SELLER", "other@gmail.com", establishment("Кафе «Навват»"));
        admin = user("ADMIN", "admin@gmail.com", null);
        offer = offer(place, 5);
    }

    @AfterEach void clean() {
        for (String t : List.of("code_attempts", "email_outbox", "training_payments", "payments", "orders", "offer_photos", "offers", "admin_audit"))
            jdbc.update("delete from " + t);
        challenges.deleteAll(); users.deleteAll(); jdbc.update("delete from establishments");
    }

    UUID establishment(String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into establishments (id, name, address, opening_hours) values (?, ?, 'Бишкек', '08:00–22:00')", id, name);
        return id;
    }

    UserAccount user(String role, String email, UUID place) {
        var u = new UserAccount(); u.name = "Айжан"; u.email = email; u.phone = "+996700123456"; u.passwordHash = "x"; u.role = role; u.establishmentId = place;
        return users.saveAndFlush(u);
    }

    UserAccount buyer(int n) { return user("USER", "buyer" + n + "@gmail.com", null); }

    UUID offer(UUID place, int portions) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into offers (id, establishment_id, title, composition, original_price, price, total_portions, remaining,
              pickup_date, pickup_start, pickup_end, created_at, category_id)
            values (?, ?, 'Набор выпечки', '2 самсы', 500, 250, ?, ?, ?, '08:00', '22:00', current_timestamp, '7b1f0c1e-0000-4000-8000-000000000001')""", id, place, portions, portions, DAY);
        return id;
    }

    RequestPostProcessor as(UserAccount u) {
        return authentication(new UsernamePasswordAuthenticationToken(new SecurityConfig.Principal(u.id, u.sessionVersion), null,
            List.of(new SimpleGrantedAuthority("ROLE_" + u.role))));
    }

    int remaining(UUID offer) { return jdbc.queryForObject("select remaining from offers where id = ?", Integer.class, offer); }
    String statusOf(UUID order) { return jdbc.queryForObject("select status from orders where id = ?", String.class, order); }
    String refundOf(UUID order) { return jdbc.queryForObject("select refund_status from orders where id = ?", String.class, order); }

    /** Оплата через учебную службу так же, как это делает страница оплаты. */
    Payments.Result pay(UUID buyer, UUID order, String card) {
        String url = payments.start(buyer, order, true);
        var callback = gateway.pay(UUID.fromString(url.substring("/pay/".length())), card, "12/30", "123");
        return payments.confirm(callback.body(), callback.signature());
    }

    UUID paidOrder(UserAccount buyer, String card) {
        UUID id = orders.book(buyer.id, offer, 1).id();
        assertEquals("paid", pay(buyer.id, id, card).status());
        return id;
    }

    // ---------- бронирование (4.6) ----------

    @Test void lastPortionGoesToExactlyOneOfManyConcurrentBuyers() throws Exception {
        UUID last = offer(place, 1);
        List<UserAccount> buyers = new ArrayList<>();
        for (int i = 0; i < 40; i++) buyers.add(buyer(i));
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (UserAccount b : buyers) results.add(pool.submit(() -> {
            start.await();
            try { orders.book(b.id, last, 1); return true; } catch (ApiError e) { return false; }
        }));
        start.countDown();
        int success = 0;
        for (var r : results) if (r.get(30, TimeUnit.SECONDS)) success++;
        pool.shutdown();
        assertEquals(1, success);
        assertEquals(0, remaining(last));
        assertEquals(1, jdbc.queryForObject("select count(*) from orders where offer_id = ?", Integer.class, last));
    }

    @Test void bookingRules() throws Exception {
        var b = buyer(1);
        var first = orders.book(b.id, offer, 2);
        assertEquals(3, remaining(offer));
        assertEquals(new BigDecimal("500.00"), jdbc.queryForObject("select amount from orders where id = ?", BigDecimal.class, first.id()));
        assertTrue(orders.book(b.id, offer, 2).existing(), "повторное нажатие открывает тот же заказ");
        UUID other = offer(place, 5);
        var e = assertThrows(ApiError.class, () -> orders.book(b.id, other, 1));
        assertEquals("У вас уже есть заказ, ожидающий оплаты", e.getMessage());
        assertEquals("Порции закончились. Посмотрите другие предложения",
            assertThrows(ApiError.class, () -> orders.book(buyer(2).id, offer, 4)).getMessage());
        assertEquals(400, assertThrows(ApiError.class, () -> orders.book(buyer(3).id, offer, 6)).status);
        // Бронирование закрывается за 30 минут до конца выдачи.
        clock.at(21, 31);
        assertEquals(409, assertThrows(ApiError.class, () -> orders.book(buyer(4).id, other, 1)).status);
        // Снятое предложение не бронируется.
        clock.at(12, 0);
        jdbc.update("update offers set withdrawn = true where id = ?", other);
        assertEquals("Предложение снято с продажи", assertThrows(ApiError.class, () -> orders.book(buyer(5).id, other, 1)).getMessage());
        // Через API: бронирует только покупатель.
        mvc.perform(post("/api/orders").with(as(seller)).with(csrf()).contentType("application/json").content("{\"offerId\":\"" + offer + "\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(post("/api/orders").with(csrf()).contentType("application/json").content("{\"offerId\":\"" + offer + "\"}"))
            .andExpect(status().isUnauthorized());
    }

    // ---------- оплата (4.7) ----------

    @Test void paymentConfirmationIsSignedCheckedAndIdempotent() throws Exception {
        var b = buyer(1);
        UUID id = orders.book(b.id, offer, 1).id();
        assertEquals("Подтвердите, что ознакомлены с правилами отмены и возврата",
            assertThrows(ApiError.class, () -> payments.start(b.id, id, false)).getMessage());
        String url = payments.start(b.id, id, true);
        UUID session = UUID.fromString(url.substring(5));
        // Отказ банка: заказ не меняется, можно повторить.
        var declined = gateway.pay(session, TrainingPaymentGateway.DECLINED_CARD, "12/30", "123");
        assertEquals("ignored", payments.confirm(declined.body(), declined.signature()).status());
        assertEquals("AWAITING_PAYMENT", statusOf(id));
        var ok = gateway.pay(session, "4111111111111111", "12/30", "123");
        // Неверная подпись и подделанная сумма отклоняются.
        mvc.perform(post("/api/payments/callback").contentType("application/json").content(ok.body()).header("X-Signature", "00"))
            .andExpect(status().isBadRequest());
        String forged = ok.body().replace("250.00", "1.00");
        mvc.perform(post("/api/payments/callback").contentType("application/json").content(forged).header("X-Signature", gateway.sign(forged)))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("Сумма не совпадает с заказом"));
        // Настоящее подтверждение — без CSRF, по подписи.
        mvc.perform(post("/api/payments/callback").contentType("application/json").content(ok.body()).header("X-Signature", ok.signature()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("paid"));
        assertEquals("PAID", statusOf(id));
        String code = jdbc.queryForObject("select pickup_code from orders where id = ?", String.class, id);
        assertTrue(code.matches("\\d{6}"));
        // Повтор того же подтверждения ничего не меняет.
        mvc.perform(post("/api/payments/callback").contentType("application/json").content(ok.body()).header("X-Signature", ok.signature()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("duplicate"));
        assertEquals(1, jdbc.queryForObject("select count(*) from payments where order_id = ?", Integer.class, id));
        assertEquals(code, jdbc.queryForObject("select pickup_code from orders where id = ?", String.class, id));
        assertEquals(1, jdbc.queryForObject("select count(*) from email_outbox where subject like '%оплачен%'", Integer.class));
        // Покупатель видит код и QR-код.
        mvc.perform(get("/orders/" + id).with(as(b))).andExpect(status().isOk()).andExpect(content().string(containsString(code)));
        mvc.perform(get("/orders/" + id + "/qr.png").with(as(b))).andExpect(status().isOk()).andExpect(content().contentType("image/png"));
        mvc.perform(get("/orders/" + id).with(as(buyer(2)))).andExpect(status().isNotFound());
    }

    @Test void paymentAfterReservationExpiredIsRefunded() {
        var b = buyer(1);
        UUID id = orders.book(b.id, offer, 1).id();
        String url = payments.start(b.id, id, true);
        clock.plusMinutes(4);
        jobs.runAll();
        assertEquals("CANCELLED", statusOf(id));
        assertEquals(5, remaining(offer), "порция вернулась в продажу");
        var late = gateway.pay(UUID.fromString(url.substring(5)), "4111111111111111", "12/30", "123");
        assertEquals("refund", payments.confirm(late.body(), late.signature()).status());
        assertEquals("CANCELLED", statusOf(id));
        assertEquals("REFUNDED", refundOf(id));
    }

    /** Запустить задачи одновременно; вернуть результаты (исключение — как результат). */
    List<Object> together(int threads, List<Callable<Object>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (var t : tasks) futures.add(pool.submit(() -> { start.await(); try { return t.call(); } catch (Exception e) { return e; } }));
        start.countDown();
        List<Object> results = new ArrayList<>();
        for (var f : futures) results.add(f.get(30, TimeUnit.SECONDS));
        pool.shutdown();
        return results;
    }

    @Test void sameConfirmationSentManyTimesAtOnceIsAppliedOnce() throws Exception {
        var b = buyer(1);
        UUID id = orders.book(b.id, offer, 1).id();
        String url = payments.start(b.id, id, true);
        var ok = gateway.pay(UUID.fromString(url.substring(5)), "4111111111111111", "12/30", "123");
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) calls.add(() -> payments.confirm(ok.body(), ok.signature()).status());
        var results = together(10, calls);
        assertEquals(1, results.stream().filter("paid"::equals).count(), results.toString());
        assertEquals(9, results.stream().filter("duplicate"::equals).count(), results.toString());
        assertEquals("PAID", statusOf(id));
        assertEquals(1, jdbc.queryForObject("select count(*) from payments where order_id = ?", Integer.class, id));
        assertEquals(1, jdbc.queryForObject("select count(*) from email_outbox where subject like '%оплачен%'", Integer.class));
        assertEquals("NONE", refundOf(id));
    }

    @Test void doubleClickOnPayChargesOnce() throws Exception {
        var b = buyer(1);
        UUID id = orders.book(b.id, offer, 1).id();
        UUID session = UUID.fromString(payments.start(b.id, id, true).substring(5));
        var results = together(2, List.of(
            () -> gateway.pay(session, "4111111111111111", "12/30", "123"),
            () -> gateway.pay(session, "4111111111111111", "12/30", "123")));
        assertEquals(1, results.stream().filter(r -> r instanceof TrainingPaymentGateway.Callback).count(), results.toString());
    }

    @Test void secondSuccessfulPaymentOfPaidOrderIsRefunded() {
        var b = buyer(1);
        UUID id = orders.book(b.id, offer, 1).id();
        String first = payments.start(b.id, id, true), second = payments.start(b.id, id, true);
        var a = gateway.pay(UUID.fromString(first.substring(5)), "4111111111111111", "12/30", "123");
        var c = gateway.pay(UUID.fromString(second.substring(5)), "5555555555554444", "12/30", "123");
        assertEquals("paid", payments.confirm(a.body(), a.signature()).status());
        assertEquals("refund", payments.confirm(c.body(), c.signature()).status());
        assertEquals("PAID", statusOf(id), "первая оплата остаётся в силе");
        assertEquals("REFUNDED", refundOf(id));
        assertEquals(1, jdbc.queryForObject("select count(*) from payments where order_id = ? and kind = 'REFUND' and status = 'SUCCEEDED'", Integer.class, id));
    }

    @Test void offerCancelledWhilePaymentArrivesNeverLeavesPaidOrder() throws Exception {
        for (int round = 0; round < 10; round++) {
            UUID tomorrowOffer = UUID.randomUUID();
            jdbc.update("""
                insert into offers (id, establishment_id, title, composition, original_price, price, total_portions, remaining,
                  pickup_date, pickup_start, pickup_end, created_at, category_id)
                values (?, ?, 'Завтрашний набор', 'хлеб', 400, 200, 3, 3, ?, '08:00', '22:00', current_timestamp, '7b1f0c1e-0000-4000-8000-000000000001')""", tomorrowOffer, place, DAY.plusDays(1));
            var b = buyer(100 + round);
            UUID id = orders.book(b.id, tomorrowOffer, 1).id();
            var cb = gateway.pay(UUID.fromString(payments.start(b.id, id, true).substring(5)), "4111111111111111", "12/30", "123");
            together(2, List.of(
                () -> payments.confirm(cb.body(), cb.signature()).status(),
                () -> orders.cancelOffer(place, tomorrowOffer, "SELLER", seller.id, "Нет продуктов")));
            assertEquals("CANCELLED", statusOf(id), "раунд " + round);
            assertEquals("REFUNDED", refundOf(id), "раунд " + round);
            assertEquals(3, remaining(tomorrowOffer), "раунд " + round);
        }
    }

    @Test void queuedMailIsSentOnceEvenIfRetriedConcurrently() throws Exception {
        UUID paid = paidOrder(buyer(1), "4111111111111111");
        UUID mailId = jdbc.queryForObject("select id from email_outbox where qr_order_id = ?", UUID.class, paid);
        jdbc.update("update email_outbox set sent_at = null, created_at = ?, next_attempt_at = ?", java.sql.Timestamp.from(clock.now.minusSeconds(120)),
            java.sql.Timestamp.from(clock.now.minusSeconds(120)));
        org.mockito.Mockito.clearInvocations(mail);
        together(4, List.of(() -> mailer.retryPending(), () -> mailer.retryPending(), () -> mailer.retryPending(), () -> mailer.retryPending()));
        org.mockito.Mockito.verify(mail, org.mockito.Mockito.times(1)).send(org.mockito.ArgumentMatchers.any(MimeMessage.class));
        assertNotNull(jdbc.queryForObject("select sent_at from email_outbox where id = ?", Object.class, mailId));
    }

    // ---------- отмена и возврат (4.10) ----------

    @Test void buyerCancelsBeforePickupWindowOnly() throws Exception {
        UUID tomorrowOffer = UUID.randomUUID();
        jdbc.update("""
            insert into offers (id, establishment_id, title, composition, original_price, price, total_portions, remaining,
              pickup_date, pickup_start, pickup_end, created_at, category_id)
            values (?, ?, 'Завтрашний набор', 'хлеб', 400, 200, 3, 3, ?, '08:00', '22:00', current_timestamp, '7b1f0c1e-0000-4000-8000-000000000001')""", tomorrowOffer, place, DAY.plusDays(1));
        var b = buyer(1);
        UUID id = orders.book(b.id, tomorrowOffer, 1).id();
        assertEquals("paid", pay(b.id, id, "4111111111111111").status());
        mvc.perform(post("/api/orders/" + id + "/cancel").with(as(b)).with(csrf())).andExpect(status().isOk());
        assertEquals("CANCELLED", statusOf(id));
        assertEquals("REFUNDED", refundOf(id));
        assertEquals(3, remaining(tomorrowOffer));
        // Сегодняшняя выдача уже идёт — отмена невозможна.
        var c = buyer(2);
        UUID today = paidOrder(c, "4111111111111111");
        mvc.perform(post("/api/orders/" + today + "/cancel").with(as(c)).with(csrf()))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("Отменить заказ можно только до начала выдачи"));
    }

    @Test void failedRefundIsFixedManuallyByAdmin() throws Exception {
        var b = buyer(1);
        UUID id = paidOrder(b, TrainingPaymentGateway.REFUND_FAILS_CARD);
        orders.cancelOffer(null, offer, "ADMIN", admin.id, "Санитарный день");
        assertEquals("CANCELLED", statusOf(id));
        assertEquals("FAILED", refundOf(id));
        mvc.perform(get("/admin/payments").with(as(admin))).andExpect(status().isOk()).andExpect(content().string(containsString("Ошибка возврата")));
        mvc.perform(post("/api/admin/orders/" + id + "/refund-manual").with(as(admin)).with(csrf()).contentType("application/json").content("{\"reason\":\"\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/orders/" + id + "/refund-manual").with(as(admin)).with(csrf()).contentType("application/json").content("{\"reason\":\"Перевод на карту\"}"))
            .andExpect(status().isOk());
        assertEquals("REFUNDED", refundOf(id));
        assertEquals("MARK_REFUNDED", jdbc.queryForObject("select action from admin_audit where target_id = ?", String.class, id));
    }

    @Test void sellerCancelsOfferOnlyAnHourBeforePickup() throws Exception {
        UUID tomorrowOffer = UUID.randomUUID();
        jdbc.update("""
            insert into offers (id, establishment_id, title, composition, original_price, price, total_portions, remaining,
              pickup_date, pickup_start, pickup_end, created_at, category_id)
            values (?, ?, 'Завтрашний набор', 'хлеб', 400, 200, 3, 3, ?, '08:00', '22:00', current_timestamp, '7b1f0c1e-0000-4000-8000-000000000001')""", tomorrowOffer, place, DAY.plusDays(1));
        var b = buyer(1);
        UUID id = orders.book(b.id, tomorrowOffer, 1).id();
        pay(b.id, id, "4111111111111111");
        mvc.perform(post("/api/seller/offers/" + tomorrowOffer + "/cancel").with(as(otherSeller)).with(csrf()).contentType("application/json").content("{}"))
            .andExpect(status().isNotFound());
        clock.now = DAY.plusDays(1).atTime(7, 30).atZone(TimeConfig.BISHKEK).toInstant();
        // Срок прошёл: в кабинете вместо кнопки — подсказка, API отказывает.
        mvc.perform(get("/seller").with(as(seller))).andExpect(status().isOk())
            .andExpect(content().string(not(containsString("Отменить заказы (1)"))))
            .andExpect(content().string(containsString("Отмена — через администратора")));
        mvc.perform(post("/api/seller/offers/" + tomorrowOffer + "/cancel").with(as(seller)).with(csrf()).contentType("application/json").content("{}"))
            .andExpect(status().isConflict());
        clock.at(12, 0);
        mvc.perform(get("/seller").with(as(seller))).andExpect(status().isOk())
            .andExpect(content().string(containsString("Отменить заказы (1)")));
        mvc.perform(post("/api/seller/offers/" + tomorrowOffer + "/cancel").with(as(seller)).with(csrf()).contentType("application/json").content("{\"reason\":\"Нет продуктов\"}"))
            .andExpect(status().isOk());
        assertEquals("CANCELLED", statusOf(id));
        assertEquals("REFUNDED", refundOf(id));
        assertTrue(jdbc.queryForObject("select withdrawn from offers where id = ?", Boolean.class, tomorrowOffer));
    }

    // ---------- выдача (4.9) ----------

    @Test void issueByCodeInOwnEstablishmentAndWindow() throws Exception {
        var b = buyer(1);
        UUID id = paidOrder(b, "4111111111111111");
        String code = jdbc.queryForObject("select pickup_code from orders where id = ?", String.class, id);
        String wrong = code.equals("000000") ? "111111" : "000000";
        mvc.perform(post("/api/seller/orders/check").with(as(seller)).with(csrf()).contentType("application/json").content("{\"code\":\"" + wrong + "\"}"))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.message").value("Код не найден. Проверьте цифры"));
        mvc.perform(post("/api/seller/orders/check").with(as(otherSeller)).with(csrf()).contentType("application/json").content("{\"code\":\"" + code + "\"}"))
            .andExpect(status().isNotFound());
        mvc.perform(post("/api/seller/orders/check").with(as(seller)).with(csrf()).contentType("application/json").content("{\"code\":\"" + code + "\",\"orderId\":\"" + id + "\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.buyerName").value("Айжан")).andExpect(jsonPath("$.inWindow").value(true))
            .andExpect(jsonPath("$.buyerEmail").doesNotExist());
        mvc.perform(post("/api/seller/orders/" + id + "/issue").with(as(otherSeller)).with(csrf())).andExpect(status().isNotFound());
        clock.at(7, 0);
        mvc.perform(post("/api/seller/orders/" + id + "/issue").with(as(seller)).with(csrf()))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("Выдача возможна только в окно выдачи"));
        clock.at(12, 0);
        mvc.perform(post("/api/seller/orders/" + id + "/issue").with(as(seller)).with(csrf())).andExpect(status().isOk());
        assertEquals("ISSUED", statusOf(id));
        assertEquals(seller.id, jdbc.queryForObject("select issued_by from orders where id = ?", UUID.class, id));
        mvc.perform(post("/api/seller/orders/" + id + "/issue").with(as(seller)).with(csrf()))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("Заказ уже выдан"));
        // Статистика заведения (11.1).
        mvc.perform(get("/seller").with(as(seller))).andExpect(status().isOk()).andExpect(content().string(containsString("250\u00a0сом")));
    }

    @Test void tooManyWrongCodesBlockCheckingForFifteenMinutes() throws Exception {
        var b = buyer(1);
        UUID id = paidOrder(b, "4111111111111111");
        String code = jdbc.queryForObject("select pickup_code from orders where id = ?", String.class, id);
        for (int i = 0; i < 9; i++)
            mvc.perform(post("/api/seller/orders/check").with(as(seller)).with(csrf()).contentType("application/json").content("{\"code\":\"12345\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/seller/orders/check").with(as(seller)).with(csrf()).contentType("application/json").content("{\"code\":\"12345\"}"))
            .andExpect(status().isTooManyRequests());
        mvc.perform(post("/api/seller/orders/check").with(as(seller)).with(csrf()).contentType("application/json").content("{\"code\":\"" + code + "\"}"))
            .andExpect(status().isTooManyRequests());
        clock.plusMinutes(16);
        mvc.perform(post("/api/seller/orders/check").with(as(seller)).with(csrf()).contentType("application/json").content("{\"code\":\"" + code + "\"}"))
            .andExpect(status().isOk());
    }

    // ---------- планировщик (7.6) ----------

    @Test void schedulerExpiresReservationsAndPickupsAndSendsReminders() {
        var waiting = orders.book(buyer(1).id, offer, 2).id();
        UUID paid = paidOrder(buyer(2), "4111111111111111");
        clock.plusMinutes(3);
        jobs.runAll();
        assertEquals("CANCELLED", statusOf(waiting));
        assertEquals("SYSTEM", jdbc.queryForObject("select cancelled_by from orders where id = ?", String.class, waiting));
        assertEquals(4, remaining(offer));
        jobs.runAll(); // повторный проход ничего не меняет
        assertEquals(4, remaining(offer));
        clock.at(22, 0);
        jobs.runAll();
        assertEquals("EXPIRED", statusOf(paid));

        UUID tomorrowOffer = UUID.randomUUID();
        jdbc.update("""
            insert into offers (id, establishment_id, title, composition, original_price, price, total_portions, remaining,
              pickup_date, pickup_start, pickup_end, created_at, category_id)
            values (?, ?, 'Завтрашний набор', 'хлеб', 400, 200, 3, 3, ?, '08:00', '22:00', current_timestamp, '7b1f0c1e-0000-4000-8000-000000000001')""", tomorrowOffer, place, DAY.plusDays(1));
        clock.at(12, 0);
        var b = buyer(3);
        UUID reminded = orders.book(b.id, tomorrowOffer, 1).id();
        pay(b.id, reminded, "4111111111111111");
        jobs.runAll();
        assertFalse(jdbc.queryForObject("select reminder_sent from orders where id = ?", Boolean.class, reminded));
        clock.now = DAY.plusDays(1).atTime(7, 35).atZone(TimeConfig.BISHKEK).toInstant();
        jobs.runAll();
        jobs.runAll();
        assertTrue(jdbc.queryForObject("select reminder_sent from orders where id = ?", Boolean.class, reminded));
        assertEquals(1, jdbc.queryForObject("select count(*) from email_outbox where subject like '%Скоро выдача%'", Integer.class));
    }

    // ---------- администратор и страницы ----------

    @Test void adminBlocksEstablishmentAndPagesRender() throws Exception {
        var b = buyer(1);
        UUID id = paidOrder(b, "4111111111111111");
        mvc.perform(get("/api/catalog")).andExpect(jsonPath("$[0].title").value("Набор выпечки"));
        mvc.perform(post("/api/admin/establishments/" + place + "/block").with(as(admin)).with(csrf()).contentType("application/json").content("{\"blocked\":true}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/establishments/" + place + "/block").with(as(admin)).with(csrf()).contentType("application/json").content("{\"blocked\":true,\"reason\":\"Жалобы\"}"))
            .andExpect(status().isOk());
        mvc.perform(get("/api/catalog")).andExpect(jsonPath("$.length()").value(0));
        assertEquals("PAID", statusOf(id), "оплаченный заказ остаётся в силе");
        for (String page : List.of("/admin", "/admin/establishments", "/admin/offers", "/admin/payments", "/admin/stats", "/admin/audit"))
            mvc.perform(get(page).with(as(admin))).andExpect(status().isOk());
        mvc.perform(get("/admin/audit").with(as(admin))).andExpect(content().string(containsString("Жалобы")));
        for (String page : List.of("/seller", "/seller?period=month", "/seller/orders", "/seller/orders?status=PAID", "/seller/issue"))
            mvc.perform(get(page).with(as(seller))).andExpect(status().isOk());
        mvc.perform(get("/orders").with(as(b))).andExpect(status().isOk()).andExpect(content().string(containsString("Набор выпечки")));
        mvc.perform(get("/profile").with(as(b))).andExpect(status().isOk()).andExpect(content().string(containsString("получено заказов")));
        // Роли: покупатель не попадает к администратору и сотруднику, сотрудник — к заказам покупателя.
        mvc.perform(get("/admin/payments").with(as(b))).andExpect(status().isForbidden());
        mvc.perform(post("/api/seller/orders/check").with(as(b)).with(csrf()).contentType("application/json").content("{\"code\":\"123456\"}"))
            .andExpect(status().isForbidden());
        mvc.perform(get("/orders").with(as(seller))).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/orders/" + id + "/refund").with(as(seller)).with(csrf()).contentType("application/json").content("{\"reason\":\"x\"}"))
            .andExpect(status().isForbidden());
    }
}
