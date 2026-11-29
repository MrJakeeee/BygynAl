package com.example.bygynal.order;

import com.example.bygynal.config.TimeConfig;

import java.math.BigDecimal;
import java.time.*;
import java.util.UUID;

/**
 * Заказ вместе с данными набора и заведения — всё, что нужно страницам заказа, выдачи и письмам.
 * Окно выдачи — часы работы заведения в день выдачи (сохраняются в предложении и после первой продажи не меняются).
 */
public record OrderView(UUID id, long number, UUID offerId, UUID establishmentId, UUID buyerId,
                        String buyerName, String buyerEmail, String title, String composition, String allergens,
                        String placeName, String address, String placePhone, int quantity,
                        BigDecimal unitPrice, BigDecimal originalPrice, BigDecimal amount,
                        Status status, Refund refund, String pickupCode,
                        LocalDate pickupDate, LocalTime pickupStart, LocalTime pickupEnd,
                        Instant createdAt, Instant reservedUntil, Instant paidAt, Instant issuedAt,
                        Instant cancelledAt, String cancelledBy, String cancelReason) {

    /** Статусы заказа (ТЗ 6.4) с цветом из ТЗ 8.2. */
    public enum Status {
        AWAITING_PAYMENT("Ожидает оплаты", "yellow"), PAID("Оплачен", "blue"), ISSUED("Заказ выдан", "green"),
        CANCELLED("Отменен", "red"), EXPIRED("Время получения истекло", "grey");
        public final String title, color;
        Status(String title, String color) { this.title = title; this.color = color; }
        public boolean active() { return this == AWAITING_PAYMENT || this == PAID; }
    }

    /** Статусы возврата денег (ТЗ 6.5). */
    public enum Refund {
        NONE("Нет"), PENDING("Ожидает возврата"), REFUNDED("Возвращено"), FAILED("Ошибка возврата");
        public final String title;
        Refund(String title) { this.title = title; }
    }

    public Instant windowStart() { return ZonedDateTime.of(pickupDate, pickupStart, TimeConfig.BISHKEK).toInstant(); }
    public Instant windowEnd() { return ZonedDateTime.of(pickupDate, pickupEnd, TimeConfig.BISHKEK).toInstant(); }

    /** Сэкономлено покупателем: разница между исходной ценой и ценой со скидкой. */
    public BigDecimal saved() { return originalPrice.subtract(unitPrice).multiply(BigDecimal.valueOf(quantity)); }

    /** Текст QR-кода (4.8.3): номер заказа и код получения. */
    public String qrText() { return "BUGUNAL|" + id + "|" + pickupCode; }

    /** Время по Бишкеку для показа на страницах (6.7.1). */
    public LocalDateTime createdLocal() { return local(createdAt); }
    public LocalDateTime paidLocal() { return local(paidAt); }
    public LocalDateTime issuedLocal() { return local(issuedAt); }
    public LocalDateTime cancelledLocal() { return local(cancelledAt); }
    private static LocalDateTime local(Instant i) { return i == null ? null : LocalDateTime.ofInstant(i, TimeConfig.BISHKEK); }

    public String cancelledByTitle() {
        if (cancelledBy == null) return "";
        return switch (cancelledBy) {
            case "BUYER" -> "Покупатель"; case "SELLER" -> "Заведение"; case "ADMIN" -> "Администратор"; default -> "Система";
        };
    }
}
