package com.example.bygynal.stats;

import com.example.bygynal.common.Times;
import com.example.bygynal.config.TimeConfig;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

/**
 * Отчётность (ТЗ 11). Период задаётся днями выдачи (для заведения) или датами событий (для сервиса)
 * в часовом поясе Бишкека, обе границы включительно.
 */
@Service
public class Stats {
    private final JdbcTemplate jdbc;

    public Stats(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 11.1: продано и выдано порций, выручка, доля неявок. */
    public record Establishment(long sold, long issued, BigDecimal revenue, long expired, long paidTotal) {
        public int noShowPercent() { return paidTotal == 0 ? 0 : (int) Math.round(expired * 100.0 / paidTotal); }
    }

    public Establishment establishment(UUID establishmentId, LocalDate from, LocalDate to) {
        return jdbc.queryForObject("""
            select coalesce(sum(case when o.status in ('PAID', 'ISSUED', 'EXPIRED') then o.quantity end), 0) as sold,
                   coalesce(sum(case when o.status = 'ISSUED' then o.quantity end), 0) as issued,
                   coalesce(sum(case when o.status in ('ISSUED', 'EXPIRED') then o.amount end), 0) as revenue,
                   count(case when o.status = 'EXPIRED' then 1 end) as expired,
                   count(case when o.status in ('PAID', 'ISSUED', 'EXPIRED') then 1 end) as paid_total
              from orders o join offers f on f.id = o.offer_id
             where f.establishment_id = ? and f.pickup_date between ? and ?""",
            (rs, n) -> new Establishment(rs.getLong("sold"), rs.getLong("issued"), rs.getBigDecimal("revenue"),
                rs.getLong("expired"), rs.getLong("paid_total")), establishmentId, from, to);
    }

    /** 11.2: статистика сервиса для администратора. */
    public record ServiceStats(long saved, BigDecimal turnover, long refunds, BigDecimal refundSum, long failedRefunds,
                          long activeEstablishments, long activeBuyers, long expired, long paidTotal) {
        public int noShowPercent() { return paidTotal == 0 ? 0 : (int) Math.round(expired * 100.0 / paidTotal); }
    }

    public ServiceStats service(LocalDate from, LocalDate to) {
        Timestamp start = Timestamp.from(from.atStartOfDay(TimeConfig.BISHKEK).toInstant());
        Timestamp end = Timestamp.from(to.plusDays(1).atStartOfDay(TimeConfig.BISHKEK).toInstant());
        long saved = jdbc.queryForObject("select coalesce(sum(quantity), 0) from orders where status = 'ISSUED' and issued_at >= ? and issued_at < ?",
            Long.class, start, end);
        BigDecimal paid = jdbc.queryForObject("select coalesce(sum(amount), 0) from payments where kind = 'PAYMENT' and status = 'SUCCEEDED' and created_at >= ? and created_at < ?",
            BigDecimal.class, start, end);
        var refunds = jdbc.queryForMap("""
            select count(*) as total, coalesce(sum(case when status = 'SUCCEEDED' then amount end), 0) as refunded,
                   count(case when status = 'FAILED' then 1 end) as failed
              from payments where kind = 'REFUND' and created_at >= ? and created_at < ?""", start, end);
        BigDecimal refunded = (BigDecimal) refunds.get("refunded");
        long establishments = jdbc.queryForObject("select count(distinct establishment_id) from offers where created_at >= ? and created_at < ?",
            Long.class, start, end);
        long buyers = jdbc.queryForObject("select count(distinct buyer_id) from orders where created_at >= ? and created_at < ?", Long.class, start, end);
        var noShow = jdbc.queryForMap("""
            select count(case when o.status = 'EXPIRED' then 1 end) as expired,
                   count(case when o.status in ('PAID', 'ISSUED', 'EXPIRED') then 1 end) as paid_total
              from orders o join offers f on f.id = o.offer_id where f.pickup_date between ? and ?""", from, to);
        return new ServiceStats(saved, paid.subtract(refunded).setScale(2, RoundingMode.HALF_UP), ((Number) refunds.get("total")).longValue(),
            refunded, ((Number) refunds.get("failed")).longValue(), establishments, buyers,
            ((Number) noShow.get("expired")).longValue(), ((Number) noShow.get("paid_total")).longValue());
    }

    /** Статистика покупателя (4.2.3): полученные заказы и сэкономленная сумма. */
    public record Buyer(long received, BigDecimal saved) {}

    public Buyer buyer(UUID buyerId) {
        return jdbc.queryForObject("""
            select count(*) as received, coalesce(sum((f.original_price - f.price) * o.quantity), 0) as saved
              from orders o join offers f on f.id = o.offer_id where o.buyer_id = ? and o.status = 'ISSUED'""",
            (rs, n) -> new Buyer(rs.getLong("received"), rs.getBigDecimal("saved")), buyerId);
    }

    // ---------- разбивки для графиков и отчётов ----------
    // «Продано» — оплаченные и не отменённые заказы (оплачен, выдан, не забран); «выручка» — деньги, которые остались
    // у заведения: выданные и не забранные заказы. День — дата выдачи набора.

    private static final String SOLD = "o.status in ('PAID', 'ISSUED', 'EXPIRED')";
    private static final String KEPT = "o.status in ('ISSUED', 'EXPIRED')";

    /** Точка графика: день, заказов, порций, выручка и высота столбика в процентах от максимума периода. */
    public record DayPoint(LocalDate day, long orders, long portions, BigDecimal revenue, int height) {}

    public List<DayPoint> serviceByDay(LocalDate from, LocalDate to) { return byDay(null, from, to); }

    public List<DayPoint> establishmentByDay(UUID establishmentId, LocalDate from, LocalDate to) { return byDay(establishmentId, from, to); }

    private List<DayPoint> byDay(UUID establishmentId, LocalDate from, LocalDate to) {
        Map<LocalDate, Object[]> rows = new HashMap<>();
        String sql = "select f.pickup_date as sale_day, count(case when " + SOLD + " then 1 end) as orders,"
            + " coalesce(sum(case when " + SOLD + " then o.quantity end), 0) as portions,"
            + " coalesce(sum(case when " + KEPT + " then o.amount end), 0) as revenue"
            + " from orders o join offers f on f.id = o.offer_id where f.pickup_date between ? and ?"
            + (establishmentId == null ? "" : " and f.establishment_id = ?") + " group by f.pickup_date";
        Object[] args = establishmentId == null ? new Object[]{from, to} : new Object[]{from, to, establishmentId};
        jdbc.query(sql, rs -> { rows.put(rs.getObject("sale_day", LocalDate.class), new Object[]{rs.getLong("orders"), rs.getLong("portions"), rs.getBigDecimal("revenue")}); }, args);
        long max = rows.values().stream().mapToLong(r -> (Long) r[1]).max().orElse(0);
        List<DayPoint> out = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            Object[] r = rows.getOrDefault(d, new Object[]{0L, 0L, BigDecimal.ZERO});
            long portions = (Long) r[1];
            out.add(new DayPoint(d, (Long) r[0], portions, ((BigDecimal) r[2]).setScale(2, RoundingMode.HALF_UP),
                max == 0 ? 0 : (int) Math.max(portions > 0 ? 4 : 0, Math.round(portions * 100.0 / max))));
        }
        return out;
    }

    /** Продажи по категориям. */
    public record CategoryRow(String name, String icon, long orders, long portions, BigDecimal revenue) {}

    public List<CategoryRow> serviceByCategory(LocalDate from, LocalDate to) { return byCategory(null, from, to); }

    public List<CategoryRow> establishmentByCategory(UUID establishmentId, LocalDate from, LocalDate to) { return byCategory(establishmentId, from, to); }

    private List<CategoryRow> byCategory(UUID establishmentId, LocalDate from, LocalDate to) {
        String sql = "select c.name, c.icon, count(case when " + SOLD + " then 1 end) as orders,"
            + " coalesce(sum(case when " + SOLD + " then o.quantity end), 0) as portions,"
            + " coalesce(sum(case when " + KEPT + " then o.amount end), 0) as revenue"
            + " from orders o join offers f on f.id = o.offer_id join categories c on c.id = f.category_id"
            + " where f.pickup_date between ? and ?" + (establishmentId == null ? "" : " and f.establishment_id = ?")
            + " group by c.name, c.icon, c.sort_order having count(case when " + SOLD + " then 1 end) > 0 order by portions desc, c.sort_order";
        Object[] args = establishmentId == null ? new Object[]{from, to} : new Object[]{from, to, establishmentId};
        return jdbc.query(sql, (rs, n) -> new CategoryRow(rs.getString("name"), rs.getString("icon"), rs.getLong("orders"),
            rs.getLong("portions"), rs.getBigDecimal("revenue")), args);
    }

    /** Итоги по заведению за период (для администратора). */
    public record PlaceRow(String name, String type, long offers, long portions, long issued, long expired, BigDecimal revenue) {
        public int noShowPercent() { long paid = portions; return paid == 0 ? 0 : (int) Math.round(expired * 100.0 / paid); }
    }

    public List<PlaceRow> serviceByEstablishment(LocalDate from, LocalDate to) {
        return jdbc.query("""
            select e.name, e.place_type,
                   (select count(*) from offers f2 where f2.establishment_id = e.id and f2.pickup_date between ? and ?) as offers,
                   coalesce(sum(case when o.status in ('PAID', 'ISSUED', 'EXPIRED') then o.quantity end), 0) as portions,
                   coalesce(sum(case when o.status = 'ISSUED' then o.quantity end), 0) as issued,
                   coalesce(sum(case when o.status = 'EXPIRED' then o.quantity end), 0) as expired,
                   coalesce(sum(case when o.status in ('ISSUED', 'EXPIRED') then o.amount end), 0) as revenue
              from establishments e
              left join offers f on f.establishment_id = e.id and f.pickup_date between ? and ?
              left join orders o on o.offer_id = f.id
             group by e.id, e.name, e.place_type
             order by revenue desc, portions desc, e.name""",
            (rs, n) -> new PlaceRow(rs.getString("name"), rs.getString("place_type"), rs.getLong("offers"), rs.getLong("portions"),
                rs.getLong("issued"), rs.getLong("expired"), rs.getBigDecimal("revenue")), from, to, from, to);
    }

    /** Итоги по набору заведения за период (для отчёта заведения). */
    public record OfferRow(LocalDate day, String title, String category, BigDecimal price, int total, long sold, long issued, long expired, BigDecimal revenue) {}

    public List<OfferRow> establishmentOffers(UUID establishmentId, LocalDate from, LocalDate to) {
        return jdbc.query("""
            select f.pickup_date, f.title, c.name as category, f.price, f.total_portions,
                   coalesce(sum(case when o.status in ('PAID', 'ISSUED', 'EXPIRED') then o.quantity end), 0) as sold,
                   coalesce(sum(case when o.status = 'ISSUED' then o.quantity end), 0) as issued,
                   coalesce(sum(case when o.status = 'EXPIRED' then o.quantity end), 0) as expired,
                   coalesce(sum(case when o.status in ('ISSUED', 'EXPIRED') then o.amount end), 0) as revenue
              from offers f join categories c on c.id = f.category_id left join orders o on o.offer_id = f.id
             where f.establishment_id = ? and f.pickup_date between ? and ?
             group by f.id, f.pickup_date, f.title, c.name, f.price, f.total_portions
             order by f.pickup_date, f.title""",
            (rs, n) -> new OfferRow(rs.getObject("pickup_date", LocalDate.class), rs.getString("title"), rs.getString("category"),
                rs.getBigDecimal("price"), rs.getInt("total_portions"), rs.getLong("sold"), rs.getLong("issued"), rs.getLong("expired"),
                rs.getBigDecimal("revenue")), establishmentId, from, to);
    }

    /** Строка реестра заказов. */
    public record OrderRow(long number, LocalDateTime created, LocalDate day, String place, String title, int quantity,
                           BigDecimal amount, String status, String refund, String buyer) {}

    /** Заказы за период по дате выдачи: заведения ({@code establishmentId}) или все. Неоплаченные брони не включаются. */
    public List<OrderRow> orders(UUID establishmentId, LocalDate from, LocalDate to) {
        String sql = """
            select o.order_number, o.created_at, f.pickup_date, e.name as place, f.title, o.quantity, o.amount, o.status, o.refund_status, u.name as buyer
              from orders o join offers f on f.id = o.offer_id join establishments e on e.id = f.establishment_id join app_users u on u.id = o.buyer_id
             where f.pickup_date between ? and ? and o.status <> 'AWAITING_PAYMENT'""" + (establishmentId == null ? "" : " and f.establishment_id = ?")
            + " order by f.pickup_date, o.order_number";
        Object[] args = establishmentId == null ? new Object[]{from, to} : new Object[]{from, to, establishmentId};
        return jdbc.query(sql, (rs, n) -> new OrderRow(rs.getLong("order_number"), Times.local(rs.getObject("created_at")),
            rs.getObject("pickup_date", LocalDate.class), rs.getString("place"), rs.getString("title"), rs.getInt("quantity"),
            rs.getBigDecimal("amount"), rs.getString("status"), rs.getString("refund_status"), rs.getString("buyer")), args);
    }

    /** Строка реестра платежей. */
    public record PaymentRow(LocalDateTime created, String kind, String status, BigDecimal amount, long order, String place,
                             String buyer, String providerId, String reason) {}

    public List<PaymentRow> payments(LocalDate from, LocalDate to) {
        Timestamp start = Timestamp.from(from.atStartOfDay(TimeConfig.BISHKEK).toInstant());
        Timestamp end = Timestamp.from(to.plusDays(1).atStartOfDay(TimeConfig.BISHKEK).toInstant());
        return jdbc.query("""
            select p.created_at, p.kind, p.status, p.amount, o.order_number, e.name as place, u.name as buyer, p.provider_payment_id, coalesce(p.reason, p.error) as reason
              from payments p join orders o on o.id = p.order_id join offers f on f.id = o.offer_id
              join establishments e on e.id = f.establishment_id join app_users u on u.id = o.buyer_id
             where p.created_at >= ? and p.created_at < ? order by p.created_at, p.id""",
            (rs, n) -> new PaymentRow(Times.local(rs.getObject("created_at")), rs.getString("kind"), rs.getString("status"),
                rs.getBigDecimal("amount"), rs.getLong("order_number"), rs.getString("place"), rs.getString("buyer"),
                rs.getString("provider_payment_id"), rs.getString("reason")), start, end);
    }
}
