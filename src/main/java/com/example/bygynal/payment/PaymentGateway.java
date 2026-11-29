package com.example.bygynal.payment;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Платёжная служба за отдельным интерфейсом (ТЗ 5.4.1): учебную службу можно заменить реальным шлюзом
 * (Элкарт, MBank, ELQR), не меняя логику заказов.
 */
public interface PaymentGateway {
    /** Создать платёж и вернуть адрес страницы оплаты, куда переходит покупатель. */
    String startPayment(UUID orderId, long orderNumber, BigDecimal amount);

    /** Проверить подпись подтверждения (HMAC-SHA256, ТЗ 4.7.4). */
    boolean verifySignature(String body, String signature);

    /** Вернуть деньги по платежу. {@code true} — служба подтвердила возврат. */
    boolean refund(String providerPaymentId, BigDecimal amount);
}
