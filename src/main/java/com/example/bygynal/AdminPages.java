package com.example.bygynal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

/** Разделы панели администратора (ТЗ 4.15): заведения, предложения, платежи и возвраты, статистика, журнал. */
@Controller
public class AdminPages {
    private final JdbcTemplate jdbc;
    private final Stats stats;
    private final Clock clock;

    public AdminPages(JdbcTemplate jdbc, Stats stats, Clock clock) { this.jdbc = jdbc; this.stats = stats; this.clock = clock; }

    private List<Map<String, Object>> places() {
        return jdbc.queryForList("select id, name from establishments order by name");
    }

    /** 4.15.2: заведения — создание, изменение, блокировка; учётные записи сотрудников. */
    @GetMapping("/admin/establishments")
    String establishments(Model model) {
        model.addAttribute("places", jdbc.queryForList("""
            select e.id, e.name, e.address, e.place_type, e.phone, e.opening_hours, e.blocked,
                   (select count(*) from app_users u where u.establishment_id = e.id) as staff,
                   (select count(*) from offers f where f.establishment_id = e.id and f.withdrawn = false and f.remaining > 0) as offers
              from establishments e order by e.name"""));
        return "admin-establishments";
    }

    public record AdminOffer(UUID id, String title, String place, UUID establishmentId, java.math.BigDecimal price,
                             int remaining, int total, LocalDate date, LocalTime start, LocalTime end,
                             Offers.Status status, String reason, int paidOrders) {}

    /** 4.15.3: все предложения с фильтрами; снятие с причиной. */
    @GetMapping("/admin/offers")
    String offers(Model model, @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String place,
                  @RequestParam(defaultValue = "") String status) {
        LocalDateTime now = LocalDateTime.now(clock);
        List<AdminOffer> all = jdbc.query("""
            select f.id, f.title, e.name, f.establishment_id, f.price, f.remaining, f.total_portions, f.pickup_date, f.pickup_start, f.pickup_end,
                   f.withdrawn, f.withdraw_reason, (select count(*) from orders o where o.offer_id = f.id and o.status = 'PAID') as paid
              from offers f join establishments e on e.id = f.establishment_id
             where (? = '' or lower(f.title) like ? or lower(e.name) like ?) and (? = '' or cast(f.establishment_id as varchar(36)) = ?)
             order by f.pickup_date desc, f.created_at desc limit 300""",
            (rs, n) -> {
                LocalDate date = rs.getObject("pickup_date", LocalDate.class);
                LocalTime end = rs.getObject("pickup_end", LocalTime.class);
                int remaining = rs.getInt("remaining");
                Offers.Status s = rs.getBoolean("withdrawn") ? Offers.Status.WITHDRAWN
                    : !now.isBefore(LocalDateTime.of(date, end)) ? Offers.Status.FINISHED
                    : remaining == 0 ? Offers.Status.SOLD_OUT : Offers.Status.ACTIVE;
                return new AdminOffer(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("name"),
                    rs.getObject("establishment_id", UUID.class), rs.getBigDecimal("price"), remaining, rs.getInt("total_portions"),
                    date, rs.getObject("pickup_start", LocalTime.class), end, s, rs.getString("withdraw_reason"), rs.getInt("paid"));
            },
            q.trim(), "%" + q.trim().toLowerCase(Locale.ROOT) + "%", "%" + q.trim().toLowerCase(Locale.ROOT) + "%", place, place);
        model.addAttribute("offers", status.isBlank() ? all : all.stream().filter(o -> o.status().name().equals(status)).toList());
        model.addAttribute("places", places());
        model.addAttribute("q", q); model.addAttribute("place", place); model.addAttribute("status", status);
        return "admin-offers";
    }

    /** 4.15.4, 4.15.5: оплаты и возвраты с фильтрами; заказы, по которым нужен ручной возврат. */
    @GetMapping("/admin/payments")
    String payments(Model model, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                    @RequestParam(defaultValue = "") String kind, @RequestParam(defaultValue = "") String status,
                    @RequestParam(defaultValue = "") String place) {
        LocalDate today = LocalDate.now(clock);
        LocalDate start = from == null ? today.minusDays(29) : from, end = to == null ? today : to;
        if (end.isBefore(start)) { LocalDate t = start; start = end; end = t; }
        model.addAttribute("payments", Times.localize(jdbc.queryForList("""
            select p.created_at, p.kind, p.status, p.amount, p.reason, p.error, p.provider_payment_id,
                   o.id as order_id, o.order_number, e.name as place, u.name as buyer
              from payments p join orders o on o.id = p.order_id join offers f on f.id = o.offer_id
              join establishments e on e.id = f.establishment_id join app_users u on u.id = o.buyer_id
             where p.created_at >= ? and p.created_at < ? and (? = '' or p.kind = ?) and (? = '' or p.status = ?)
               and (? = '' or cast(f.establishment_id as varchar(36)) = ?)
             order by p.created_at desc limit 500""",
            Timestamp.from(start.atStartOfDay(TimeConfig.BISHKEK).toInstant()), Timestamp.from(end.plusDays(1).atStartOfDay(TimeConfig.BISHKEK).toInstant()),
            kind, kind, status, status, place, place), "created_at"));
        // Ручной возврат нужен по ошибке автоматического возврата или по неявке (по обращению покупателя, 4.11.2).
        model.addAttribute("attention", jdbc.queryForList("""
            select o.id, o.order_number, o.status, o.refund_status, o.amount, o.cancel_reason, f.title, f.pickup_date, e.name as place, u.name as buyer
              from orders o join offers f on f.id = o.offer_id join establishments e on e.id = f.establishment_id join app_users u on u.id = o.buyer_id
             where o.refund_status = 'FAILED' or (o.status = 'EXPIRED' and o.refund_status = 'NONE')
             order by case when o.refund_status = 'FAILED' then 0 else 1 end, o.created_at desc limit 200"""));
        model.addAttribute("places", places());
        model.addAttribute("from", start); model.addAttribute("to", end);
        model.addAttribute("kind", kind); model.addAttribute("status", status); model.addAttribute("place", place);
        return "admin-payments";
    }

    /** 4.15.6, 11.2: статистика сервиса за период. */
    @GetMapping("/admin/stats")
    String stats(Model model, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        LocalDate today = LocalDate.now(clock);
        LocalDate start = from == null ? today.minusDays(29) : from, end = to == null ? today : to;
        if (end.isBefore(start)) { LocalDate t = start; start = end; end = t; }
        model.addAttribute("stats", stats.service(start, end));
        model.addAttribute("from", start); model.addAttribute("to", end);
        return "admin-stats";
    }

    /** 4.15.7: журнал действий администраторов. */
    @GetMapping("/admin/audit")
    String audit(Model model) {
        model.addAttribute("entries", Times.localize(jdbc.queryForList("""
            select a.occurred_at, a.action, a.target_id, a.details, u.name as actor
              from admin_audit a left join app_users u on u.id = a.actor_id order by a.occurred_at desc limit 300"""), "occurred_at"));
        return "admin-audit";
    }
}
