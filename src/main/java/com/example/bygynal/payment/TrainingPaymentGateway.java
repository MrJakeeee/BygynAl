package com.example.bygynal.payment;

import com.example.bygynal.common.ApiError;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.*;

/**
 * Учебная платёжная служба (ТЗ 3.5). Показывает страницу оплаты картой Visa или Mastercard,
 * сообщает результат подписанным подтверждением и выполняет возвраты.
 *
 * Тестовые карты (любой будущий срок, любой CVC):
 * <ul>
 *   <li>4111 1111 1111 1111, 5555 5555 5555 4444 — оплата проходит;</li>
 *   <li>4000 0000 0000 0002 — банк отклоняет оплату;</li>
 *   <li>4000 0000 0000 0119 — оплата проходит, но возврат на эту карту не проходит (для проверки «Ошибки возврата»).</li>
 * </ul>
 * Полный номер карты не сохраняется (ТЗ 5.3.5).
 */
@Service
public class TrainingPaymentGateway implements PaymentGateway {
    public static final String DECLINED_CARD = "4000000000000002";
    public static final String REFUND_FAILS_CARD = "4000000000000119";

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final byte[] secret;

    public TrainingPaymentGateway(JdbcTemplate jdbc, Clock clock, @Value("${app.payment.secret}") String secret) {
        if (secret == null || secret.length() < 16) throw new IllegalStateException("app.payment.secret: не короче 16 символов");
        this.jdbc = jdbc; this.clock = clock; this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    // ---------- сторона магазина ----------

    @Override
    public String startPayment(UUID orderId, long orderNumber, BigDecimal amount) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into training_payments (id, order_id, amount, status, created_at) values (?, ?, ?, 'NEW', ?)",
            id, orderId, amount, Timestamp.from(clock.instant()));
        return "/pay/" + id;
    }

    @Override
    public boolean verifySignature(String body, String signature) {
        if (body == null || signature == null) return false;
        byte[] expected = sign(body).getBytes(StandardCharsets.US_ASCII);
        // Сравнение за постоянное время, чтобы подпись нельзя было подобрать по времени ответа.
        return MessageDigest.isEqual(expected, signature.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }

    @Override
    @Transactional
    public boolean refund(String providerPaymentId, BigDecimal amount) {
        UUID id;
        try { id = UUID.fromString(providerPaymentId); } catch (IllegalArgumentException e) { return false; }
        var rows = jdbc.queryForList("select status, amount, refunded, refunds_fail from training_payments where id = ? for update", id);
        if (rows.isEmpty()) return false;
        var p = rows.get(0);
        if (!"SUCCEEDED".equals(p.get("status")) || Boolean.TRUE.equals(p.get("refunds_fail"))) return false;
        BigDecimal left = ((BigDecimal) p.get("amount")).subtract((BigDecimal) p.get("refunded"));
        if (amount.compareTo(left) > 0) return false;
        jdbc.update("update training_payments set refunded = refunded + ? where id = ?", amount, id);
        return true;
    }

    // ---------- сторона платёжной службы ----------

    public record Session(UUID id, UUID orderId, BigDecimal amount, String status) {}

    public Optional<Session> session(UUID id) {
        return jdbc.query("select id, order_id, amount, status from training_payments where id = ?",
            (rs, n) -> new Session(rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class),
                rs.getBigDecimal("amount"), rs.getString("status")), id).stream().findFirst();
    }

    /** Подписанное подтверждение, которое служба отправляет магазину. */
    public record Callback(String body, String signature) {}

    /**
     * Провести оплату картой. Неверные данные карты — ошибка формы (оплата не начиналась).
     * Отказ банка — подтверждение с результатом FAILED: заказ не меняется, покупатель может повторить (4.7.6).
     */
    @Transactional
    public Callback pay(UUID sessionId, String cardNumber, String expiry, String cvc) {
        Session s = session(sessionId).orElseThrow(() -> new ApiError(404, "Платёж не найден"));
        if (!"NEW".equals(s.status()) && !"FAILED".equals(s.status())) throw new ApiError(409, "Этот платёж уже проведён");
        String card = cardNumber == null ? "" : cardNumber.replaceAll("[\\s-]", "");
        if (!card.matches("\\d{16}") || !luhn(card)) throw new ApiError(400, "Проверьте номер карты");
        if (!visa(card) && !mastercard(card)) throw new ApiError(400, "Принимаются только карты Visa и Mastercard");
        if (expiry == null || !expiry.trim().matches("(0[1-9]|1[0-2])/\\d{2}")) throw new ApiError(400, "Укажите срок действия в формате ММ/ГГ");
        String[] mmYy = expiry.trim().split("/");
        var lastDay = java.time.YearMonth.of(2000 + Integer.parseInt(mmYy[1]), Integer.parseInt(mmYy[0])).atEndOfMonth();
        if (lastDay.isBefore(java.time.LocalDate.now(clock))) throw new ApiError(400, "Срок действия карты истёк");
        if (cvc == null || !cvc.trim().matches("\\d{3}")) throw new ApiError(400, "CVC — три цифры на обороте карты");

        boolean ok = !DECLINED_CARD.equals(card);
        // Условное обновление: при двойном нажатии «Оплатить» платёж проводится один раз.
        int changed = jdbc.update("""
            update training_payments set status = ?, card_last4 = ?, refunds_fail = ?, paid_at = ?
             where id = ? and status in ('NEW', 'FAILED')""",
            ok ? "SUCCEEDED" : "FAILED", card.substring(12), REFUND_FAILS_CARD.equals(card),
            ok ? Timestamp.from(clock.instant()) : null, sessionId);
        if (changed == 0) throw new ApiError(409, "Этот платёж уже проведён");
        // Каждая попытка оплаты — отдельный платёж для магазина: у отказа и успеха разные идентификаторы.
        String paymentId = ok ? sessionId.toString() : UUID.randomUUID().toString();
        String body = "{\"paymentId\":\"" + paymentId + "\",\"orderId\":\"" + s.orderId() + "\",\"amount\":\""
            + s.amount().setScale(2) + "\",\"currency\":\"KGS\",\"result\":\"" + (ok ? "SUCCEEDED" : "FAILED") + "\"}";
        return new Callback(body, sign(body));
    }

    public String sign(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static boolean luhn(String digits) {
        int sum = 0;
        for (int i = 0; i < digits.length(); i++) {
            int d = digits.charAt(digits.length() - 1 - i) - '0';
            if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9; }
            sum += d;
        }
        return sum % 10 == 0;
    }

    static boolean visa(String card) { return card.startsWith("4"); }

    static boolean mastercard(String card) {
        int two = Integer.parseInt(card.substring(0, 2)), four = Integer.parseInt(card.substring(0, 4));
        return (two >= 51 && two <= 55) || (four >= 2221 && four <= 2720);
    }
}
