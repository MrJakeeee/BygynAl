package com.example.bygynal.admin;

import com.example.bygynal.category.Categories;
import com.example.bygynal.common.PageResult;
import com.example.bygynal.common.Times;
import com.example.bygynal.config.TimeConfig;
import com.example.bygynal.offer.Offers;
import com.example.bygynal.stats.Stats;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

/**
 * Разделы панели администратора (ТЗ 4.15): заведения, предложения, категории, платежи и возвраты, статистика, журнал.
 * Длинные списки выводятся по {@link #PAGE} записей на странице.
 */
@Controller
public class AdminPages {
    /** Записей на одной странице списка. */
    static final int PAGE = 20;

    private final JdbcTemplate jdbc;
    private final Stats stats;
    private final Clock clock;
    private final Categories categories;

    public AdminPages(JdbcTemplate jdbc, Stats stats, Clock clock, Categories categories) {
        this.jdbc = jdbc; this.stats = stats; this.clock = clock; this.categories = categories;
    }

    private List<Map<String, Object>> places() {
        return jdbc.queryForList("select id, name from establishments order by name");
    }

    /** Страница строк: {@code from} — часть запроса от «from» до конца условий, без сортировки. */
    private PageResult<Map<String, Object>> rows(String select, String from, String order, List<Object> args, Integer page) {
        long total = jdbc.queryForObject("select count(*) " + from, Long.class, args.toArray());
        return PageResult.of(PageResult.pageNumber(page), PAGE, total, (limit, offset) -> {
            List<Object> a = new ArrayList<>(args);
            a.add(limit); a.add(offset);
            return jdbc.queryForList(select + " " + from + " " + order + " limit ? offset ?", a.toArray());
        });
    }

    private static Timestamp startOf(LocalDate d) { return Timestamp.from(d.atStartOfDay(TimeConfig.BISHKEK).toInstant()); }

    /** 4.15.2: заведения — создание, изменение, блокировка; учётные записи сотрудников. */
    @GetMapping("/admin/establishments")
    String establishments(Model model, @RequestParam(defaultValue = "") String q, @RequestParam(required = false) Integer page) {
        String term = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        model.addAttribute("places", rows("""
            select e.id, e.name, e.address, e.place_type, e.phone, e.opening_hours, e.blocked,
                   (select count(*) from app_users u where u.establishment_id = e.id) as staff,
                   (select count(*) from offers f where f.establishment_id = e.id and f.withdrawn = false and f.remaining > 0) as offers""",
            "from establishments e where lower(e.name) like ? or lower(e.address) like ?", "order by e.name, e.id",
            List.of(term, term), page));
        model.addAttribute("q", q);
        model.addAttribute("total", jdbc.queryForObject("select count(*) from establishments", Long.class));
        return "admin-establishments";
    }

    public record AdminOffer(UUID id, String title, String place, UUID establishmentId, java.math.BigDecimal price,
                             int remaining, int total, LocalDate date, LocalTime start, LocalTime end,
                             Offers.Status status, String reason, int paidOrders, String category, String categoryIcon) {}

    /** 4.15.3: все предложения с фильтрами; снятие с причиной. Статус считается в SQL, чтобы фильтр работал вместе со страницами. */
    @GetMapping("/admin/offers")
    String offers(Model model, @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String place,
                  @RequestParam(defaultValue = "") String status, @RequestParam(defaultValue = "") String category,
                  @RequestParam(required = false) Integer page) {
        LocalDateTime now = LocalDateTime.now(clock);
        StringBuilder where = new StringBuilder("""
            from offers f join establishments e on e.id = f.establishment_id join categories c on c.id = f.category_id
             where (lower(f.title) like ? or lower(e.name) like ?)""");
        String term = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        List<Object> args = new ArrayList<>(List.of(term, term));
        if (!place.isBlank()) { where.append(" and cast(f.establishment_id as varchar(36)) = ?"); args.add(place); }
        if (!category.isBlank()) { where.append(" and cast(f.category_id as varchar(36)) = ?"); args.add(category); }
        String finished = "(f.pickup_date < ? or (f.pickup_date = ? and f.pickup_end <= ?))";
        switch (status) {
            case "WITHDRAWN" -> where.append(" and f.withdrawn = true");
            case "FINISHED" -> { where.append(" and f.withdrawn = false and ").append(finished); args.addAll(List.of(now.toLocalDate(), now.toLocalDate(), now.toLocalTime())); }
            case "SOLD_OUT" -> { where.append(" and f.withdrawn = false and f.remaining = 0 and not ").append(finished); args.addAll(List.of(now.toLocalDate(), now.toLocalDate(), now.toLocalTime())); }
            case "ACTIVE" -> { where.append(" and f.withdrawn = false and f.remaining > 0 and not ").append(finished); args.addAll(List.of(now.toLocalDate(), now.toLocalDate(), now.toLocalTime())); }
            default -> { }
        }
        model.addAttribute("offers", rows("""
            select f.id, f.title, e.name, f.establishment_id, f.price, f.remaining, f.total_portions, f.pickup_date, f.pickup_start, f.pickup_end,
                   f.withdrawn, f.withdraw_reason, c.name as category, c.icon as category_icon,
                   (select count(*) from orders o where o.offer_id = f.id and o.status = 'PAID') as paid""",
            where.toString(), "order by f.pickup_date desc, f.created_at desc, f.id", args, page).map(r -> toOffer(r, now)));
        model.addAttribute("places", places());
        model.addAttribute("categories", categories.list(false));
        model.addAttribute("q", q); model.addAttribute("place", place); model.addAttribute("status", status); model.addAttribute("category", category);
        return "admin-offers";
    }

    private static AdminOffer toOffer(Map<String, Object> r, LocalDateTime now) {
        LocalDate date = Times.date(r.get("pickup_date"));
        LocalTime end = Times.time(r.get("pickup_end"));
        int remaining = ((Number) r.get("remaining")).intValue();
        Offers.Status s = Boolean.TRUE.equals(r.get("withdrawn")) ? Offers.Status.WITHDRAWN
            : !now.isBefore(LocalDateTime.of(date, end)) ? Offers.Status.FINISHED
            : remaining == 0 ? Offers.Status.SOLD_OUT : Offers.Status.ACTIVE;
        return new AdminOffer((UUID) r.get("id"), (String) r.get("title"), (String) r.get("name"), (UUID) r.get("establishment_id"),
            (java.math.BigDecimal) r.get("price"), remaining, ((Number) r.get("total_portions")).intValue(), date,
            Times.time(r.get("pickup_start")), end, s, (String) r.get("withdraw_reason"), ((Number) r.get("paid")).intValue(),
            (String) r.get("category"), (String) r.get("category_icon"));
    }

    /** Категории наборов: добавление, переименование, иконка, порядок, скрытие. */
    @GetMapping("/admin/categories")
    String categories(Model model) {
        model.addAttribute("categories", categories.list(false));
        model.addAttribute("icons", Categories.ICONS);
        return "admin-categories";
    }

    /** 4.15.4, 4.15.5: оплаты и возвраты с фильтрами; заказы, по которым нужен ручной возврат. */
    @GetMapping("/admin/payments")
    String payments(Model model, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                    @RequestParam(defaultValue = "") String kind, @RequestParam(defaultValue = "") String status,
                    @RequestParam(defaultValue = "") String place, @RequestParam(required = false) Integer page) {
        LocalDate today = LocalDate.now(clock);
        LocalDate start = from == null ? today.minusDays(29) : from, end = to == null ? today : to;
        if (end.isBefore(start)) { LocalDate t = start; start = end; end = t; }
        var result = rows("""
            select p.created_at, p.kind, p.status, p.amount, p.reason, p.error, p.provider_payment_id,
                   o.id as order_id, o.order_number, e.name as place, u.name as buyer""", """
              from payments p join orders o on o.id = p.order_id join offers f on f.id = o.offer_id
              join establishments e on e.id = f.establishment_id join app_users u on u.id = o.buyer_id
             where p.created_at >= ? and p.created_at < ? and (? = '' or p.kind = ?) and (? = '' or p.status = ?)
               and (? = '' or cast(f.establishment_id as varchar(36)) = ?)""",
            "order by p.created_at desc, p.id", List.of(startOf(start), startOf(end.plusDays(1)), kind, kind, status, status, place, place), page);
        model.addAttribute("payments", new PageResult<>(Times.localize(new ArrayList<>(result.items()), "created_at"), result.page(), result.size(), result.total()));
        // Ручной возврат нужен по ошибке автоматического возврата или по неявке (по обращению покупателя, 4.11.2).
        model.addAttribute("attention", jdbc.queryForList("""
            select o.id, o.order_number, o.status, o.refund_status, o.amount, o.cancel_reason, f.title, f.pickup_date, e.name as place, u.name as buyer
              from orders o join offers f on f.id = o.offer_id join establishments e on e.id = f.establishment_id join app_users u on u.id = o.buyer_id
             where o.refund_status = 'FAILED' or (o.status = 'EXPIRED' and o.refund_status = 'NONE')
             order by case when o.refund_status = 'FAILED' then 0 else 1 end, o.created_at desc limit 50"""));
        model.addAttribute("places", places());
        model.addAttribute("from", start); model.addAttribute("to", end);
        model.addAttribute("kind", kind); model.addAttribute("status", status); model.addAttribute("place", place);
        return "admin-payments";
    }

    /** 4.15.6, 11.2: статистика сервиса за период: показатели, продажи по дням, по категориям и по заведениям. */
    @GetMapping("/admin/stats")
    String stats(Model model, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        LocalDate today = LocalDate.now(clock);
        LocalDate start = from == null ? today.minusDays(29) : from, end = to == null ? today : to;
        if (end.isBefore(start)) { LocalDate t = start; start = end; end = t; }
        model.addAttribute("stats", stats.service(start, end));
        model.addAttribute("days", stats.serviceByDay(start, end));
        model.addAttribute("byCategory", stats.serviceByCategory(start, end));
        model.addAttribute("byPlace", stats.serviceByEstablishment(start, end));
        model.addAttribute("from", start); model.addAttribute("to", end);
        return "admin-stats";
    }

    /** 4.15.7: журнал действий администраторов. */
    @GetMapping("/admin/audit")
    String audit(Model model, @RequestParam(required = false) Integer page) {
        var result = rows("select a.occurred_at, a.action, a.target_id, a.details, u.name as actor",
            "from admin_audit a left join app_users u on u.id = a.actor_id", "order by a.occurred_at desc, a.id", List.of(), page);
        model.addAttribute("entries", new PageResult<>(Times.localize(new ArrayList<>(result.items()), "occurred_at"), result.page(), result.size(), result.total()));
        return "admin-audit";
    }
}
