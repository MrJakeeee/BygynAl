package com.example.bygynal.order;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Сроки и лимиты заказов (ТЗ 5.4.2, 6.6). Значения задаются в application.yaml, а не в коде.
 *
 * Окно выдачи набора — часы работы заведения в день выдачи. Поэтому бронь возможна,
 * пока до закрытия остаётся не меньше {@code bookingStopMinutes}: покупатель должен успеть прийти.
 */
@Component
public class OrderSettings {
    /** Срок брони на оплату (4.6.1). */
    @Value("${app.orders.reservation-minutes:3}") public int reservationMinutes;
    /** За сколько минут до конца окна выдачи прекращается бронирование. */
    @Value("${app.orders.booking-stop-minutes:30}") public int bookingStopMinutes;
    /** Сотрудник отменяет предложение с оплаченными заказами не позднее чем за час до начала выдачи (4.4.7). */
    @Value("${app.orders.offer-cancel-minutes:60}") public int offerCancelMinutes;
    /** Напоминание покупателю до начала выдачи (4.12). */
    @Value("${app.orders.reminder-minutes:30}") public int reminderMinutes;
    /** Сколько порций одного набора можно взять в один заказ. */
    @Value("${app.orders.max-quantity:5}") public int maxQuantity;
    /** 4.9.6: столько неверных кодов за {@code codeWindowMinutes} блокируют проверку на {@code codeLockMinutes}. */
    @Value("${app.orders.code-max-failures:10}") public int codeMaxFailures;
    @Value("${app.orders.code-window-minutes:15}") public int codeWindowMinutes;
    @Value("${app.orders.code-lock-minutes:15}") public int codeLockMinutes;
    /** Повторная отправка писем (4.12.3): не больше стольких попыток. */
    @Value("${app.mail-max-attempts:10}") public int mailMaxAttempts;
}
