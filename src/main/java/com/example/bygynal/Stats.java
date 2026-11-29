package com.example.bygynal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.*;
import java.util.UUID;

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
            select coalesce(sum(case when o.status in ('PAID', 'ISSUED') then o.quantity end), 0) as sold,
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
}
