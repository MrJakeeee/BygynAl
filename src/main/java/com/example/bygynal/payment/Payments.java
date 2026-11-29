package com.example.bygynal.payment;

import com.example.bygynal.common.ApiError;
import com.example.bygynal.order.OrderView;
import com.example.bygynal.order.Orders;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.*;

/**
 * Оплата заказа (ТЗ 4.7, 6.3, 7.4). Единственный источник статуса оплаты — подписанное подтверждение
 * платёжной службы; возврат покупателя на сайт статус не меняет.
 */
@Service
public class Payments {
    private static final Logger log = LoggerFactory.getLogger(Payments.class);
    private final JdbcTemplate jdbc;
    private final PaymentGateway gateway;
    private final Orders orders;
    private final Refunds refunds;
    private final Clock clock;
    private final ObjectMapper json;

    public Payments(JdbcTemplate jdbc, PaymentGateway gateway, Orders orders, Refunds refunds, Clock clock, ObjectMapper json) {
        this.jdbc = jdbc; this.gateway = gateway; this.orders = orders; this.refunds = refunds; this.clock = clock; this.json = json;
    }

    /** Переход к оплате: покупатель подтвердил правила (4.7.2), бронь ещё действует. */
    @Transactional
    public String start(UUID buyerId, UUID orderId, boolean agreed) {
        OrderView o = orders.forBuyer(buyerId, orderId);
        if (o.status() != OrderView.Status.AWAITING_PAYMENT) throw new ApiError(409, "Заказ уже не ожидает оплаты");
        if (!clock.instant().isBefore(o.reservedUntil())) throw new ApiError(409, "Время на оплату истекло. Порция вернулась в продажу");
        if (!agreed) throw new ApiError(400, "Подтвердите, что ознакомлены с правилами отмены и возврата");
        return gateway.startPayment(o.id(), o.number(), o.amount());
    }

    public record Result(String status, String message) {}

    /**
     * Подтверждение платёжной службы (7.4). Неподписанное или неверное — отклоняется и записывается в журнал.
     * Повторное подтверждение того же платежа — «успешно» без действий (идемпотентность, 4.7.5).
     */
    @Transactional
    public Result confirm(String body, String signature) {
        if (!gateway.verifySignature(body, signature)) {
            log.warn("Отклонено подтверждение оплаты: неверная подпись. Тело: {}", body);
            throw new ApiError(400, "Неверная подпись");
        }
        JsonNode n;
        UUID orderId;
        BigDecimal amount;
        String paymentId, result;
        try {
            n = json.readTree(body);
            paymentId = n.get("paymentId").asText();
            orderId = UUID.fromString(n.get("orderId").asText());
            amount = new BigDecimal(n.get("amount").asText());
            result = n.get("result").asText();
        } catch (Exception e) {
            log.warn("Отклонено подтверждение оплаты: неверный формат. Тело: {}", body);
            throw new ApiError(400, "Неверный формат подтверждения");
        }
        var order = jdbc.queryForList("select status, amount from orders where id = ? for update", orderId);
        if (order.isEmpty()) {
            log.warn("Отклонено подтверждение оплаты {}: заказ {} не найден", paymentId, orderId);
            throw new ApiError(400, "Заказ не найден");
        }
        if (amount.compareTo((BigDecimal) order.get(0).get("amount")) != 0) {
            log.warn("Отклонено подтверждение оплаты {}: сумма {} не совпадает с заказом {}", paymentId, amount, orderId);
            throw new ApiError(400, "Сумма не совпадает с заказом");
        }
        if (!"SUCCEEDED".equals(result)) {
            // Статус заказа не меняется: покупатель может повторить оплату, пока действует бронь (7.4.6).
            log.info("Платёж {} по заказу {} не прошёл", paymentId, orderId);
            return new Result("ignored", "Оплата не прошла. Попробуйте ещё раз");
        }
        Integer known = jdbc.queryForObject("select count(*) from payments where provider_payment_id = ?", Integer.class, paymentId);
        if (known != null && known > 0) {
            log.info("Повторное подтверждение платежа {} — без изменений", paymentId);
            return new Result("duplicate", "Платёж уже обработан");
        }
        Instant now = clock.instant();
        jdbc.update("""
            insert into payments (id, order_id, provider_payment_id, kind, amount, status, created_at, finished_at)
            values (?, ?, ?, 'PAYMENT', ?, 'SUCCEEDED', ?, ?)""",
            UUID.randomUUID(), orderId, paymentId, amount, Timestamp.from(now), Timestamp.from(now));
        log.info("Подтверждение платежа {} по заказу {} принято", paymentId, orderId);

        if (orders.markPaid(orderId)) return new Result("paid", "Заказ оплачен");

        // Оплата пришла, когда бронь уже снята (или заказ уже оплачен другим платежом): деньги возвращаются (4.7.7, 6.3.4).
        orders.expireReservation(orderId);
        String reason = "PAID".equals(order.get(0).get("status")) || "ISSUED".equals(order.get(0).get("status"))
            ? "Повторная оплата уже оплаченного заказа" : "Оплата пришла после окончания брони";
        refunds.start(orderId, paymentId, reason, null);
        log.info("Платёж {} по заказу {} возвращается: {}", paymentId, orderId, reason);
        return new Result("refund", reason);
    }
}
