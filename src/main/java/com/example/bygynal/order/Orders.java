package com.example.bygynal.order;

import com.example.bygynal.common.ApiError;
import com.example.bygynal.common.PageResult;
import com.example.bygynal.common.Times;
import com.example.bygynal.config.TimeConfig;
import com.example.bygynal.notification.Mailer;
import com.example.bygynal.payment.Refunds;

import com.example.bygynal.order.OrderView.Refund;
import com.example.bygynal.order.OrderView.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

/**
 * Заказы: бронирование (ТЗ 4.6, 7.3), оплата (7.4), отмена и возврат (4.10), истечение (4.11), выдача (4.9, 7.5).
 *
 * Каждая смена статуса — условная операция «UPDATE … WHERE status = исходный» (ТЗ 5.2.2), поэтому одновременные
 * действия покупателя, платёжной службы, сотрудника и планировщика не приводят к противоречивому состоянию:
 * изменение выполняет тот, кто успел первым, остальные видят, что строка уже не изменилась.
 */
@Service
public class Orders {
    private static final Logger log = LoggerFactory.getLogger(Orders.class);
    static final String SELECT = """
        select o.id, o.order_number, o.offer_id, o.buyer_id, o.quantity, o.status, o.amount, o.pickup_code, o.reserved_until,
               o.paid_at, o.issued_at, o.refund_status, o.created_at, o.cancelled_at, o.cancelled_by, o.cancel_reason,
               f.title, f.composition, f.allergens, f.price, f.original_price, f.pickup_date, f.pickup_start, f.pickup_end,
               f.establishment_id, e.name as place_name, e.address, e.phone as place_phone, u.name as buyer_name, u.email as buyer_email
          from orders o
          join offers f on f.id = o.offer_id
          join establishments e on e.id = f.establishment_id
          join app_users u on u.id = o.buyer_id
        """;

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final OrderSettings settings;
    private final Mailer mailer;
    private final Refunds refunds;
    private final SecureRandom random = new SecureRandom();

    public Orders(JdbcTemplate jdbc, Clock clock, OrderSettings settings, Mailer mailer, Refunds refunds) {
        this.jdbc = jdbc; this.clock = clock; this.settings = settings; this.mailer = mailer; this.refunds = refunds;
    }

    // ---------- чтение ----------

    public Optional<OrderView> find(UUID id) {
        return jdbc.query(SELECT + " where o.id = ?", MAPPER, id).stream().findFirst();
    }

    /** Заказ покупателя; чужой — как будто его нет. */
    public OrderView forBuyer(UUID buyerId, UUID orderId) {
        return jdbc.query(SELECT + " where o.id = ? and o.buyer_id = ?", MAPPER, orderId, buyerId).stream().findFirst()
            .orElseThrow(() -> new ApiError(404, "Заказ не найден"));
    }

    /** Мои заказы (4.13.1): активные первыми, затем по дате; постранично. */
    public PageResult<OrderView> pageForBuyer(UUID buyerId, Integer page, int size) {
        long total = jdbc.queryForObject("select count(*) from orders o where o.buyer_id = ?", Long.class, buyerId);
        return PageResult.of(PageResult.pageNumber(page), size, total, (limit, offset) -> jdbc.query(SELECT + """
             where o.buyer_id = ?
             order by case when o.status in ('AWAITING_PAYMENT', 'PAID') then 0 else 1 end, o.created_at desc, o.id
             limit ? offset ?""", MAPPER, buyerId, limit, offset));
    }

    /** Заказы заведения на день выдачи с фильтром по статусу (4.14.2); постранично. */
    public PageResult<OrderView> pageForEstablishment(UUID establishmentId, LocalDate day, String status, Integer page, int size) {
        boolean all = status == null || status.isBlank();
        String where = " where f.establishment_id = ? and f.pickup_date = ? and o.status <> 'AWAITING_PAYMENT'" + (all ? "" : " and o.status = ?");
        Object[] args = all ? new Object[]{establishmentId, day} : new Object[]{establishmentId, day, status};
        long total = jdbc.queryForObject("select count(*) from orders o join offers f on f.id = o.offer_id" + where, Long.class, args);
        return PageResult.of(PageResult.pageNumber(page), size, total, (limit, offset) -> {
            List<Object> a = new ArrayList<>(List.of(args));
            a.add(limit); a.add(offset);
            return jdbc.query(SELECT + where + " order by o.order_number desc limit ? offset ?", MAPPER, a.toArray());
        });
    }

    // ---------- бронирование (4.6, 7.3) ----------

    public record Booked(UUID id, boolean existing) {}

    @Transactional
    public Booked book(UUID buyerId, UUID offerId, int quantity) {
        Instant now = clock.instant();
        // Блокируем строку покупателя: так у него не появится двух заказов «Ожидает оплаты» при двойном нажатии (4.6.4).
        var buyer = jdbc.queryForList("select role, blocked from app_users where id = ? for update", buyerId);
        if (buyer.isEmpty() || !"USER".equals(buyer.get(0).get("role"))) throw new ApiError(403, "Бронировать наборы может только покупатель");
        if (Boolean.TRUE.equals(buyer.get(0).get("blocked"))) throw new ApiError(403, "Учётная запись заблокирована администратором");

        var waiting = jdbc.queryForList("select id, offer_id, reserved_until from orders where buyer_id = ? and status = 'AWAITING_PAYMENT'", buyerId);
        for (var w : waiting) {
            UUID id = (UUID) w.get("id");
            if (Times.instant(w.get("reserved_until")).isAfter(now)) {
                if (offerId.equals(w.get("offer_id"))) return new Booked(id, true);
                throw new ApiError(409, "У вас уже есть заказ, ожидающий оплаты");
            }
            expireReservation(id); // бронь уже истекла, а планировщик ещё не успел её снять
        }

        if (quantity < 1 || quantity > settings.maxQuantity)
            throw new ApiError(400, "В один заказ — от 1 до " + settings.maxQuantity + " порций");
        var offers = jdbc.queryForList("""
            select f.price, f.withdrawn, f.pickup_date, f.pickup_end, e.blocked
              from offers f join establishments e on e.id = f.establishment_id where f.id = ?""", offerId);
        if (offers.isEmpty()) throw new ApiError(404, "Предложение не найдено");
        var offer = offers.get(0);
        if (Boolean.TRUE.equals(offer.get("withdrawn")) || Boolean.TRUE.equals(offer.get("blocked")))
            throw new ApiError(409, "Предложение снято с продажи");
        Instant end = window(offer.get("pickup_date"), offer.get("pickup_end"));
        if (!now.isBefore(end.minusSeconds(settings.bookingStopMinutes * 60L)))
            throw new ApiError(409, "Бронирование закрыто: до конца выдачи осталось меньше " + settings.bookingStopMinutes + " минут");

        // Атомарное списание порций одной командой с условием (ТЗ 6.2.1).
        int changed = jdbc.update("update offers set remaining = remaining - ? where id = ? and remaining >= ? and withdrawn = false",
            quantity, offerId, quantity);
        if (changed == 0) throw new ApiError(409, "Порции закончились. Посмотрите другие предложения");

        UUID id = UUID.randomUUID();
        long number = jdbc.queryForObject("select nextval('order_numbers')", Long.class);
        BigDecimal amount = ((BigDecimal) offer.get("price")).multiply(BigDecimal.valueOf(quantity)); // цена фиксируется (6.7.3)
        jdbc.update("""
            insert into orders (id, order_number, offer_id, buyer_id, quantity, status, amount, reserved_until, refund_status, created_at)
            values (?, ?, ?, ?, ?, 'AWAITING_PAYMENT', ?, ?, 'NONE', ?)""",
            id, number, offerId, buyerId, quantity, amount,
            Timestamp.from(now.plusSeconds(settings.reservationMinutes * 60L)), Timestamp.from(now));
        return new Booked(id, false);
    }

    // ---------- оплата (7.4) ----------

    /**
     * «Ожидает оплаты» → «Оплачен», если бронь ещё действует. Создаёт код получения и письмо.
     * Вызывается из обработки подтверждения платёжной службы в её транзакции.
     */
    @Transactional
    public boolean markPaid(UUID orderId) {
        Instant now = clock.instant();
        var order = jdbc.queryForList("""
            select f.establishment_id from orders o join offers f on f.id = o.offer_id
             where o.id = ? and o.status = 'AWAITING_PAYMENT' and o.reserved_until > ?""", orderId, Timestamp.from(now));
        if (order.isEmpty()) return false;
        UUID establishmentId = (UUID) order.get(0).get("establishment_id");
        // Оплаты заказов одного заведения подбирают код по очереди, иначе два заказа могли бы получить одинаковый код.
        jdbc.queryForList("select id from establishments where id = ? for update", establishmentId);
        String code = newCode(establishmentId);
        int changed = jdbc.update("""
            update orders set status = 'PAID', paid_at = ?, pickup_code = ?
             where id = ? and status = 'AWAITING_PAYMENT' and reserved_until > ?""",
            Timestamp.from(now), code, orderId, Timestamp.from(now));
        if (changed == 0) return false;
        mailer.orderPaid(find(orderId).orElseThrow());
        return true;
    }

    /** 6 цифр от SecureRandom, уникальные среди оплаченных заказов заведения (4.8.1, 4.8.2). */
    private String newCode(UUID establishmentId) {
        for (int i = 0; i < 50; i++) {
            String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
            Integer used = jdbc.queryForObject("""
                select count(*) from orders o join offers f on f.id = o.offer_id
                 where f.establishment_id = ? and o.status = 'PAID' and o.pickup_code = ?""", Integer.class, establishmentId, code);
            if (used != null && used == 0) return code;
        }
        throw new IllegalStateException("Не удалось подобрать свободный код получения");
    }

    // ---------- отмена (4.10, 4.4.7) ----------

    /** Покупатель отменяет свой заказ: неоплаченный — в любой момент, оплаченный — до начала выдачи. */
    @Transactional
    public void cancelByBuyer(UUID buyerId, UUID orderId) {
        OrderView o = forBuyer(buyerId, orderId);
        if (o.status() == Status.AWAITING_PAYMENT) {
            if (!cancel(o, Status.AWAITING_PAYMENT, "BUYER", "Покупатель отменил бронь", false))
                throw new ApiError(409, "Статус заказа уже изменился. Обновите страницу");
            return;
        }
        if (o.status() != Status.PAID) throw new ApiError(409, "Этот заказ уже нельзя отменить");
        if (!clock.instant().isBefore(o.windowStart())) throw new ApiError(409, "Отменить заказ можно только до начала выдачи");
        if (!cancel(o, Status.PAID, "BUYER", "Покупатель отменил заказ до начала выдачи", true))
            throw new ApiError(409, "Статус заказа уже изменился. Обновите страницу");
    }

    /**
     * Отмена предложения, по которому заведение не может выдать заказы (4.4.7): снимает предложение с продажи,
     * отменяет оплаченные заказы с возвратом денег и неоплаченные брони. Сотрудник — не позднее чем за час
     * до начала выдачи; администратор — в любое время ({@code establishmentId == null}).
     */
    @Transactional
    public int cancelOffer(UUID establishmentId, UUID offerId, String actor, UUID actorId, String reason) {
        var owner = jdbc.queryForList("select establishment_id from offers where id = ?", offerId);
        if (owner.isEmpty() || (establishmentId != null && !establishmentId.equals(owner.get(0).get("establishment_id"))))
            throw new ApiError(404, "Предложение не найдено");
        // Сначала блокируются заказы, затем предложение — в том же порядке, что при оплате, отмене и снятии брони.
        // Так подтверждение оплаты, пришедшее в этот момент, либо успевает раньше (и заказ отменяется с возвратом),
        // либо ждёт и видит уже отменённый заказ (и деньги возвращаются как за позднюю оплату).
        List<UUID> locked = jdbc.queryForList("select id from orders where offer_id = ? and status in ('AWAITING_PAYMENT', 'PAID') for update",
            UUID.class, offerId);
        var rows = jdbc.queryForList("select pickup_date, pickup_start from offers where id = ? for update", offerId);
        Instant start = window(rows.get(0).get("pickup_date"), rows.get(0).get("pickup_start"));
        if ("SELLER".equals(actor) && !clock.instant().isBefore(start.minusSeconds(settings.offerCancelMinutes * 60L)))
            throw new ApiError(409, "Отменить предложение с оплаченными заказами можно не позднее чем за "
                + settings.offerCancelMinutes + " минут до начала выдачи. Обратитесь к администратору");
        String text = reason == null || reason.isBlank() ? "Заведение не сможет выдать заказ" : reason.trim();
        jdbc.update("update offers set withdrawn = true, withdraw_reason = ? where id = ?", text, offerId);
        int cancelled = 0;
        for (UUID id : locked) {
            OrderView o = find(id).orElseThrow();
            if (o.status() != Status.AWAITING_PAYMENT && o.status() != Status.PAID) continue;
            if (cancel(o, o.status(), actor, "Отмена предложения: " + text, o.status() == Status.PAID)) cancelled++;
        }
        log.info("Предложение {} отменено ({}): отменено заказов {}", offerId, actor, cancelled);
        return cancelled;
    }

    /** Условная отмена: порции возвращаются, по оплаченному заказу запускается возврат, покупателю — письмо. */
    private boolean cancel(OrderView o, Status from, String by, String reason, boolean refund) {
        Instant now = clock.instant();
        int changed = jdbc.update("""
            update orders set status = 'CANCELLED', cancelled_at = ?, cancelled_by = ?, cancel_reason = ? where id = ? and status = ?""",
            Timestamp.from(now), by, reason, o.id(), from.name());
        if (changed == 0) return false;
        returnPortions(o.offerId(), o.quantity());
        boolean refundStarted = refund && refunds.start(o.id(), null, reason, null) != null;
        mailer.cancelled(find(o.id()).orElseThrow(), refundStarted);
        return true;
    }

    /** Возврат порций одной командой (6.2.3). Остаток не превышает общее число порций. */
    private void returnPortions(UUID offerId, int quantity) {
        jdbc.update("update offers set remaining = remaining + ? where id = ? and remaining + ? <= total_portions", quantity, offerId, quantity);
    }

    // ---------- планировщик (7.6) ----------

    /** Брони без оплаты дольше срока → «Отменен», порции снова в продаже (4.6.6, 7.6.1). */
    @Transactional
    public boolean expireReservation(UUID orderId) {
        var rows = jdbc.queryForList("select offer_id, quantity from orders where id = ? and status = 'AWAITING_PAYMENT' and reserved_until <= ?",
            orderId, Timestamp.from(clock.instant()));
        if (rows.isEmpty()) return false;
        int changed = jdbc.update("""
            update orders set status = 'CANCELLED', cancelled_at = ?, cancelled_by = 'SYSTEM', cancel_reason = ?
             where id = ? and status = 'AWAITING_PAYMENT'""",
            Timestamp.from(clock.instant()), "Время на оплату истекло. Порция вернулась в продажу", orderId);
        if (changed == 0) return false;
        returnPortions((UUID) rows.get(0).get("offer_id"), ((Number) rows.get(0).get("quantity")).intValue());
        return true;
    }

    public List<UUID> expiredReservations() {
        return jdbc.queryForList("select id from orders where status = 'AWAITING_PAYMENT' and reserved_until <= ?",
            UUID.class, Timestamp.from(clock.instant()));
    }

    /** Оплаченные заказы, окно выдачи которых закончилось (4.11.1, 7.6.2). */
    public List<UUID> overduePickups() {
        Instant now = clock.instant();
        LocalDate today = LocalDate.now(clock);
        List<UUID> ids = new ArrayList<>();
        jdbc.query("""
            select o.id, f.pickup_date, f.pickup_end from orders o join offers f on f.id = o.offer_id
             where o.status = 'PAID' and f.pickup_date <= ?""", rs -> {
            if (!now.isBefore(window(rs.getObject("pickup_date", LocalDate.class), rs.getObject("pickup_end", LocalTime.class))))
                ids.add(rs.getObject("id", UUID.class));
        }, today);
        return ids;
    }

    @Transactional
    public boolean expirePickup(UUID orderId) {
        return jdbc.update("update orders set status = 'EXPIRED' where id = ? and status = 'PAID'", orderId) == 1;
    }

    /** Оплаченные заказы, до начала выдачи которых осталось не больше 30 минут, без напоминания (7.6.4). */
    public List<UUID> dueReminders() {
        Instant now = clock.instant();
        LocalDate today = LocalDate.now(clock);
        List<UUID> ids = new ArrayList<>();
        jdbc.query("""
            select o.id, f.pickup_date, f.pickup_start from orders o join offers f on f.id = o.offer_id
             where o.status = 'PAID' and o.reminder_sent = false and f.pickup_date between ? and ?""", rs -> {
            Instant start = window(rs.getObject("pickup_date", LocalDate.class), rs.getObject("pickup_start", LocalTime.class));
            if (now.isBefore(start) && !now.isBefore(start.minusSeconds(settings.reminderMinutes * 60L)))
                ids.add(rs.getObject("id", UUID.class));
        }, today, today.plusDays(1));
        return ids;
    }

    @Transactional
    public boolean remind(UUID orderId) {
        if (jdbc.update("update orders set reminder_sent = true where id = ? and status = 'PAID' and reminder_sent = false", orderId) == 0) return false;
        mailer.reminder(find(orderId).orElseThrow());
        return true;
    }

    // ---------- выдача (4.9, 7.5) ----------

    public record IssueCard(UUID id, long number, String title, int quantity, String buyerName,
                            LocalDate pickupDate, LocalTime pickupStart, LocalTime pickupEnd, boolean inWindow) {}

    /**
     * Проверка кода сотрудником: только оплаченные заказы своего заведения на сегодня (4.9.2).
     * Неверные коды считаются; после 10 за 15 минут проверка блокируется на 15 минут (4.9.6).
     */
    @Transactional(noRollbackFor = ApiError.class)
    public IssueCard check(UUID staffId, UUID establishmentId, String code, UUID orderId) {
        Instant now = clock.instant();
        jdbc.queryForList("select id from app_users where id = ? for update", staffId); // попытки одного сотрудника — по очереди
        Integer locked = jdbc.queryForObject("select count(*) from code_attempts where staff_id = ? and kind = 'LOCK' and attempted_at > ?",
            Integer.class, staffId, Timestamp.from(now.minusSeconds(settings.codeLockMinutes * 60L)));
        if (locked != null && locked > 0) throw new ApiError(429, "Слишком много неверных кодов. Повторите через " + settings.codeLockMinutes + " минут");
        String clean = code == null ? "" : code.replaceAll("\\s", "");
        String where = " where f.establishment_id = ? and o.status = 'PAID' and o.pickup_code = ? and f.pickup_date = ?";
        List<OrderView> found = !clean.matches("\\d{6}") ? List.of()
            : orderId == null ? jdbc.query(SELECT + where, MAPPER, establishmentId, clean, LocalDate.now(clock))
            : jdbc.query(SELECT + where + " and o.id = ?", MAPPER, establishmentId, clean, LocalDate.now(clock), orderId);
        if (found.isEmpty()) {
            jdbc.update("insert into code_attempts (id, staff_id, kind, attempted_at) values (?, ?, 'FAIL', ?)", UUID.randomUUID(), staffId, Timestamp.from(now));
            Integer failures = jdbc.queryForObject("select count(*) from code_attempts where staff_id = ? and kind = 'FAIL' and attempted_at > ?",
                Integer.class, staffId, Timestamp.from(now.minusSeconds(settings.codeWindowMinutes * 60L)));
            if (failures != null && failures >= settings.codeMaxFailures) {
                jdbc.update("insert into code_attempts (id, staff_id, kind, attempted_at) values (?, ?, 'LOCK', ?)", UUID.randomUUID(), staffId, Timestamp.from(now));
                jdbc.update("delete from code_attempts where staff_id = ? and kind = 'FAIL'", staffId);
                throw new ApiError(429, "Слишком много неверных кодов. Повторите через " + settings.codeLockMinutes + " минут");
            }
            throw new ApiError(404, "Код не найден. Проверьте цифры");
        }
        OrderView o = found.get(0);
        // Сотрудник видит из данных покупателя только имя (5.3.6).
        return new IssueCard(o.id(), o.number(), o.title(), o.quantity(), o.buyerName(), o.pickupDate(), o.pickupStart(), o.pickupEnd(),
            !now.isBefore(o.windowStart()) && now.isBefore(o.windowEnd()));
    }

    /** Подтверждение выдачи: «Оплачен» → «Заказ выдан», только в окно выдачи (4.9.4, 4.9.5). */
    @Transactional
    public void issue(UUID staffId, UUID establishmentId, UUID orderId) {
        OrderView o = find(orderId).filter(v -> v.establishmentId().equals(establishmentId))
            .orElseThrow(() -> new ApiError(404, "Заказ не найден"));
        if (o.status() == Status.ISSUED) throw new ApiError(409, "Заказ уже выдан");
        if (o.status() != Status.PAID) throw new ApiError(409, "Заказ нельзя выдать: статус «" + o.status().title + "»");
        Instant now = clock.instant();
        if (now.isBefore(o.windowStart()) || !now.isBefore(o.windowEnd())) throw new ApiError(409, "Выдача возможна только в окно выдачи");
        int changed = jdbc.update("update orders set status = 'ISSUED', issued_at = ?, issued_by = ? where id = ? and status = 'PAID'",
            Timestamp.from(now), staffId, orderId);
        if (changed == 0) throw new ApiError(409, "Заказ уже выдан");
    }

    // ---------- вспомогательное ----------

    static Instant window(Object date, Object time) {
        LocalDate d = date instanceof java.sql.Date sql ? sql.toLocalDate() : (LocalDate) date;
        LocalTime t = time instanceof java.sql.Time sql ? sql.toLocalTime() : (LocalTime) time;
        return ZonedDateTime.of(d, t, TimeConfig.BISHKEK).toInstant();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return Times.instant(rs.getObject(column));
    }

    static final RowMapper<OrderView> MAPPER = (rs, n) -> new OrderView(
        rs.getObject("id", UUID.class), rs.getLong("order_number"), rs.getObject("offer_id", UUID.class),
        rs.getObject("establishment_id", UUID.class), rs.getObject("buyer_id", UUID.class),
        rs.getString("buyer_name"), rs.getString("buyer_email"), rs.getString("title"), rs.getString("composition"),
        rs.getString("allergens"), rs.getString("place_name"), rs.getString("address"), rs.getString("place_phone"),
        rs.getInt("quantity"), rs.getBigDecimal("price"), rs.getBigDecimal("original_price"), rs.getBigDecimal("amount"),
        Status.valueOf(rs.getString("status")), Refund.valueOf(rs.getString("refund_status")), rs.getString("pickup_code"),
        rs.getObject("pickup_date", LocalDate.class), rs.getObject("pickup_start", LocalTime.class), rs.getObject("pickup_end", LocalTime.class),
        instant(rs, "created_at"), instant(rs, "reserved_until"), instant(rs, "paid_at"), instant(rs, "issued_at"),
        instant(rs, "cancelled_at"), rs.getString("cancelled_by"), rs.getString("cancel_reason"));
}
