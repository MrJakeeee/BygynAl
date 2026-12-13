package com.example.bygynal.notification;

import com.example.bygynal.common.AfterCommit;
import com.example.bygynal.common.Money;
import com.example.bygynal.common.QrCodes;
import com.example.bygynal.order.OrderSettings;
import com.example.bygynal.order.OrderView;

import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static org.springframework.web.util.HtmlUtils.htmlEscape;

/**
 * Письма покупателю (ТЗ 4.12, 9.2). Письмо сначала записывается в очередь email_outbox в той же транзакции,
 * что и действие с заказом, и отправляется после фиксации. Если почта недоступна, письмо остаётся в очереди,
 * и планировщик отправит его позже (4.12.3) — само действие при этом не отменяется.
 */
@Service
public class Mailer {
    private static final Logger log = LoggerFactory.getLogger(Mailer.class);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    private final JdbcTemplate jdbc;
    private final JavaMailSender mail;
    private final QrCodes qr;
    private final Clock clock;
    private final OrderSettings settings;
    private final AfterCommit afterCommit;
    @Value("${app.mail-from}") String from;

    public Mailer(JdbcTemplate jdbc, JavaMailSender mail, QrCodes qr, Clock clock, OrderSettings settings, AfterCommit afterCommit) {
        this.jdbc = jdbc; this.mail = mail; this.qr = qr; this.clock = clock; this.settings = settings; this.afterCommit = afterCommit;
    }

    // ---------- письма о заказе ----------

    public void orderPaid(OrderView o) {
        String body = "<p>Здравствуйте, " + htmlEscape(o.buyerName()) + "!</p>"
            + "<p>Заказ №" + o.number() + " оплачен. Покажите код или QR-код сотруднику заведения.</p>"
            + "<p style=\"font-size:28px;font-weight:bold;letter-spacing:6px\">" + o.pickupCode() + "</p>"
            + "<p><img src=\"cid:qr\" alt=\"QR-код заказа\" width=\"200\" height=\"200\"></p>"
            + "<h3>Чек</h3><table cellpadding=\"4\">"
            + row("Набор", o.title() + " × " + o.quantity())
            + row("Состав", o.composition())
            + row("Цена", Money.format(o.unitPrice()) + " (вместо " + Money.format(o.originalPrice()) + ")")
            + row("Оплачено", Money.format(o.amount()))
            + "</table>" + where(o)
            + "<p>Отменить заказ с возвратом денег можно до начала выдачи. За неполученный заказ деньги автоматически не возвращаются.</p>";
        enqueue(o.buyerEmail(), "Заказ №" + o.number() + " оплачен", body, o.id());
    }

    public void reminder(OrderView o) {
        // Время начала, а не «через 30 минут»: напоминание может уйти и позже, например если заказ оплачен за 10 минут до выдачи.
        String body = "<p>Сегодня в " + o.pickupStart().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
            + " начинается выдача заказа №" + o.number() + ".</p>"
            + "<p>Код получения: <b style=\"font-size:20px;letter-spacing:4px\">" + o.pickupCode() + "</b></p>" + where(o);
        enqueue(o.buyerEmail(), "Скоро выдача заказа №" + o.number(), body, null);
    }

    public void cancelled(OrderView o, boolean refundStarted) {
        String body = "<p>Заказ №" + o.number() + " («" + htmlEscape(o.title()) + "») отменён.</p>"
            + "<p>Причина: " + htmlEscape(Objects.requireNonNullElse(o.cancelReason(), "—")) + "</p>"
            + (refundStarted ? "<p>Мы запустили возврат " + Money.format(o.amount()) + ". Отдельное письмо придёт, когда деньги вернутся.</p>"
                             : "<p>Списания денег не было.</p>");
        enqueue(o.buyerEmail(), "Заказ №" + o.number() + " отменён", body, null);
    }

    public void refundResult(String email, long number, java.math.BigDecimal amount, boolean ok) {
        String body = ok
            ? "<p>По заказу №" + number + " возвращено " + Money.format(amount) + ". Дата возврата: "
              + DATE.format(java.time.LocalDate.now(clock)) + ". Деньги поступят на карту в срок, установленный банком.</p>"
            : "<p>Автоматический возврат по заказу №" + number + " не прошёл. Администратор выполнит его вручную — дополнительных действий от вас не нужно.</p>";
        enqueue(email, "Возврат по заказу №" + number, body, null);
    }

    private static String row(String name, String value) {
        return "<tr><td style=\"color:#626b60\">" + name + "</td><td>" + htmlEscape(value) + "</td></tr>";
    }

    private static String where(OrderView o) {
        return "<h3>Где и когда забрать</h3><p>" + htmlEscape(o.placeName()) + ", " + htmlEscape(o.address()) + "<br>"
            + DATE.format(o.pickupDate()) + ", " + TIME.format(o.pickupStart()) + "–" + TIME.format(o.pickupEnd())
            + " (время по Бишкеку)</p>";
    }

    // ---------- очередь ----------

    /** Записать письмо в очередь; отправка — после фиксации транзакции. */
    public void enqueue(String recipient, String subject, String html, UUID qrOrderId) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into email_outbox (id, recipient, subject, body, qr_order_id, attempts, created_at, next_attempt_at) values (?, ?, ?, ?, ?, 0, ?, ?)",
            id, recipient, "BugunAL — " + subject, wrap(html), qrOrderId, Timestamp.from(clock.instant()), Timestamp.from(clock.instant()));
        afterCommit.run(() -> send(id));
    }

    /** Повторная отправка писем, не ушедших из-за ошибки (вызывает планировщик). */
    public int retryPending() {
        // Свежие письма не трогаем: их только что отправляет само действие (AfterCommit), иначе ушло бы два письма.
        // После ошибки письмо ждёт next_attempt_at, чтобы короткий сбой почты не исчерпал все попытки.
        List<UUID> ids = jdbc.queryForList("""
            select id from email_outbox where sent_at is null and attempts < ? and created_at < ? and next_attempt_at <= ?
            order by created_at limit 50""",
            UUID.class, settings.mailMaxAttempts, Timestamp.from(clock.instant().minusSeconds(30)), Timestamp.from(clock.instant()));
        int sent = 0;
        for (UUID id : ids) if (afterCommit.inNewTransaction(() -> send(id))) sent++;
        return sent;
    }

    /** Отправить письмо из очереди. Вызывается в транзакции: строка блокируется, поэтому письмо не уйдёт дважды. */
    boolean send(UUID id) {
        var rows = jdbc.queryForList("select recipient, subject, body, qr_order_id from email_outbox where id = ? and sent_at is null for update", id);
        if (rows.isEmpty()) return false;
        var r = rows.get(0);
        try {
            MimeMessage message = mail.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(from);
            helper.setTo((String) r.get("recipient"));
            helper.setSubject((String) r.get("subject"));
            helper.setText((String) r.get("body"), true);
            Object qrOrder = r.get("qr_order_id");
            if (qrOrder != null) {
                String text = jdbc.query("select id, pickup_code from orders where id = ?",
                    rs -> rs.next() ? "BUGUNAL|" + rs.getObject("id") + "|" + rs.getString("pickup_code") : null, qrOrder);
                if (text != null) helper.addInline("qr", new ByteArrayResource(qr.png(text, 240)), "image/png");
            }
            mail.send(message);
            jdbc.update("update email_outbox set sent_at = ?, attempts = attempts + 1, last_error = null where id = ?",
                Timestamp.from(clock.instant()), id);
            return true;
        } catch (Exception e) {
            String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            Integer attempts = jdbc.queryForObject("select attempts from email_outbox where id = ?", Integer.class, id);
            long delayMinutes = Math.min(60, 1L << Math.min(6, attempts == null ? 0 : attempts));
            jdbc.update("update email_outbox set attempts = attempts + 1, last_error = ?, next_attempt_at = ? where id = ?",
                error.length() > 500 ? error.substring(0, 500) : error, Timestamp.from(clock.instant().plusSeconds(delayMinutes * 60)), id);
            log.warn("Письмо {} не отправлено: {}", id, error);
            return false;
        }
    }

    private static String wrap(String html) {
        return "<div style=\"font-family:Arial,sans-serif;font-size:14px;color:#121c2a;max-width:560px\">"
            + "<p style=\"font-size:22px;font-weight:800;color:#1b5e20\">Bugun<span style=\"color:#a83900\">AL</span></p>"
            + html + "<p style=\"color:#626b60;font-size:12px\">Письмо отправлено автоматически, отвечать на него не нужно.</p></div>";
    }
}
