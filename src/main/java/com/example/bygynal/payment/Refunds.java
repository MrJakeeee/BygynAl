package com.example.bygynal.payment;

import com.example.bygynal.common.AfterCommit;
import com.example.bygynal.common.ApiError;
import com.example.bygynal.notification.Mailer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.*;

/**
 * Возврат денег (ТЗ 4.10, 6.5): «Ожидает возврата» → «Возвращено» или «Ошибка возврата».
 *
 * Возврат создаётся в той же транзакции, что и отмена заказа, а запрос в платёжную службу уходит после её фиксации.
 * Если запрос не дошёл (сбой сети), возврат остаётся «Ожидает возврата», и планировщик повторит его.
 */
@Service
public class Refunds {
    private static final Logger log = LoggerFactory.getLogger(Refunds.class);
    private final JdbcTemplate jdbc;
    private final PaymentGateway gateway;
    private final Mailer mailer;
    private final Clock clock;
    private final AfterCommit afterCommit;

    public Refunds(JdbcTemplate jdbc, PaymentGateway gateway, Mailer mailer, Clock clock, AfterCommit afterCommit) {
        this.jdbc = jdbc; this.gateway = gateway; this.mailer = mailer; this.clock = clock; this.afterCommit = afterCommit;
    }

    /**
     * Запустить возврат по успешному платежу. {@code providerPaymentId == null} — по последнему успешному платежу заказа.
     * Возвращает id возврата или {@code null}, если по заказу не было оплаты.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID start(UUID orderId, String providerPaymentId, String reason, UUID actorId) {
        String sql = "select provider_payment_id, amount from payments where order_id = ? and kind = 'PAYMENT' and status = 'SUCCEEDED'";
        var payment = providerPaymentId == null
            ? jdbc.queryForList(sql + " order by created_at desc", orderId)
            : jdbc.queryForList(sql + " and provider_payment_id = ?", orderId, providerPaymentId);
        if (payment.isEmpty()) return null;
        String original = (String) payment.get(0).get("provider_payment_id");
        Integer done = jdbc.queryForObject("select count(*) from payments where kind = 'REFUND' and refund_of = ? and status in ('PENDING', 'SUCCEEDED')",
            Integer.class, original);
        if (done != null && done > 0) return null; // по этому платежу возврат уже идёт или выполнен
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into payments (id, order_id, provider_payment_id, kind, amount, status, created_at, reason, created_by, refund_of)
            values (?, ?, ?, 'REFUND', ?, 'PENDING', ?, ?, ?, ?)""",
            id, orderId, "refund-" + id, payment.get(0).get("amount"), Timestamp.from(clock.instant()), reason, actorId, original);
        jdbc.update("update orders set refund_status = 'PENDING' where id = ?", orderId);
        log.info("Возврат {} по заказу {} запущен: {}", id, orderId, reason);
        afterCommit.run(() -> process(id));
        return id;
    }

    /** Отправить возврат в платёжную службу и записать результат (в отдельной транзакции). */
    public void process(UUID refundId) {
        afterCommit.inNewTransaction(() -> { processNow(refundId); return null; });
    }

    private void processNow(UUID refundId) {
        var rows = jdbc.queryForList("select order_id, amount, refund_of from payments where id = ? and kind = 'REFUND' and status = 'PENDING' for update", refundId);
        if (rows.isEmpty()) return;
        UUID orderId = (UUID) rows.get(0).get("order_id");
        BigDecimal amount = (BigDecimal) rows.get(0).get("amount");
        boolean ok = gateway.refund((String) rows.get(0).get("refund_of"), amount);
        jdbc.update("update payments set status = ?, finished_at = ?, error = ? where id = ?",
            ok ? "SUCCEEDED" : "FAILED", Timestamp.from(clock.instant()), ok ? null : "Платёжная служба отклонила возврат", refundId);
        // Статус возврата заказа: «Возвращено», только если не осталось незавершённых возвратов.
        Integer pending = jdbc.queryForObject("select count(*) from payments where order_id = ? and kind = 'REFUND' and status = 'PENDING'", Integer.class, orderId);
        Integer failed = jdbc.queryForObject("""
            select count(*) from payments f where f.order_id = ? and f.kind = 'REFUND' and f.status = 'FAILED'
              and not exists (select 1 from payments s where s.refund_of = f.refund_of and s.kind = 'REFUND' and s.status = 'SUCCEEDED')""",
            Integer.class, orderId);
        String status = pending != null && pending > 0 ? "PENDING" : failed != null && failed > 0 ? "FAILED" : "REFUNDED";
        jdbc.update("update orders set refund_status = ? where id = ?", status, orderId);
        log.info("Возврат {} по заказу {}: {}", refundId, orderId, ok ? "выполнен" : "ошибка");
        var buyer = jdbc.queryForMap("select u.email, o.order_number from orders o join app_users u on u.id = o.buyer_id where o.id = ?", orderId);
        mailer.refundResult((String) buyer.get("email"), ((Number) buyer.get("order_number")).longValue(), amount, ok);
    }

    /** Возвраты, которые не дошли до платёжной службы (например, приложение перезапускалось). */
    public int retryPending() {
        List<UUID> ids = jdbc.queryForList("select id from payments where kind = 'REFUND' and status = 'PENDING' and created_at < ?",
            UUID.class, Timestamp.from(clock.instant().minusSeconds(60)));
        for (UUID id : ids) {
            try { process(id); } catch (RuntimeException e) { log.warn("Возврат {} не обработан: {}", id, e.getMessage()); }
        }
        return ids.size();
    }

    /**
     * Ручной возврат администратором (4.10.3, 4.11.2, 4.15.5): по заказу с ошибкой возврата
     * или по заказу «Время получения истекло» по обращению покупателя.
     */
    @Transactional
    public void manual(UUID orderId, String reason, UUID adminId) {
        var order = jdbc.queryForList("select status, refund_status from orders where id = ? for update", orderId);
        if (order.isEmpty()) throw new ApiError(404, "Заказ не найден");
        String status = (String) order.get(0).get("status"), refund = (String) order.get(0).get("refund_status");
        if ("REFUNDED".equals(refund)) throw new ApiError(409, "Деньги по этому заказу уже возвращены");
        if ("PENDING".equals(refund)) throw new ApiError(409, "Возврат уже выполняется");
        if (!Set.of("CANCELLED", "EXPIRED").contains(status))
            throw new ApiError(409, "Вручную вернуть деньги можно только по отменённому заказу или заказу с истёкшим временем получения");
        // Повторная попытка после ошибки: прежний неудачный возврат не мешает новому.
        UUID id = start(orderId, null, reason, adminId);
        if (id == null) throw new ApiError(409, "По этому заказу нет оплаты для возврата");
    }

    /** Администратор вернул деньги вне платёжной службы (например, переводом) и отмечает это. */
    @Transactional
    public void markRefundedManually(UUID orderId, String reason, UUID adminId) {
        var order = jdbc.queryForList("select refund_status from orders where id = ? for update", orderId);
        if (order.isEmpty()) throw new ApiError(404, "Заказ не найден");
        if (!"FAILED".equals(order.get(0).get("refund_status"))) throw new ApiError(409, "Отметить можно только заказ с ошибкой возврата");
        var failed = jdbc.queryForList("select refund_of, amount from payments where order_id = ? and kind = 'REFUND' and status = 'FAILED' order by created_at desc", orderId);
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into payments (id, order_id, provider_payment_id, kind, amount, status, created_at, finished_at, reason, created_by, refund_of)
            values (?, ?, ?, 'REFUND', ?, 'SUCCEEDED', ?, ?, ?, ?, ?)""",
            id, orderId, "manual-" + id, failed.get(0).get("amount"), Timestamp.from(clock.instant()), Timestamp.from(clock.instant()),
            "Вручную: " + reason, adminId, failed.get(0).get("refund_of"));
        jdbc.update("update orders set refund_status = 'REFUNDED' where id = ?", orderId);
        var buyer = jdbc.queryForMap("select u.email, o.order_number from orders o join app_users u on u.id = o.buyer_id where o.id = ?", orderId);
        mailer.refundResult((String) buyer.get("email"), ((Number) buyer.get("order_number")).longValue(), (BigDecimal) failed.get(0).get("amount"), true);
    }
}
