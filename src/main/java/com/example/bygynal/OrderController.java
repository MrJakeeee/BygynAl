package com.example.bygynal;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.util.UUID;

/** API покупателя: бронирование, переход к оплате, отмена (ТЗ 4.6, 4.7, 4.10). Только роль USER. */
@RestController
@RequestMapping("/api/orders")
public class OrderController {
    private final Orders orders;
    private final Payments payments;

    public OrderController(Orders orders, Payments payments) { this.orders = orders; this.payments = payments; }

    public record Book(UUID offerId, Integer quantity) {}

    /** «Оплатить и забронировать»: повторное нажатие возвращает уже созданный заказ (4.6.4). */
    @PostMapping
    Object book(Authentication a, @RequestBody Book body) {
        if (body == null || body.offerId() == null) throw new ApiError(400, "Не выбран набор");
        Orders.Booked booked = orders.book(AuthController.id(a), body.offerId(), body.quantity() == null ? 1 : body.quantity());
        return Map.of("id", booked.id(), "existing", booked.existing());
    }

    @GetMapping("/{id}")
    Object get(Authentication a, @PathVariable UUID id) {
        OrderView o = orders.forBuyer(AuthController.id(a), id);
        return Map.of("id", o.id(), "number", o.number(), "status", o.status(), "statusTitle", o.status().title,
            "refund", o.refund(), "refundTitle", o.refund().title);
    }

    public record Pay(boolean agree) {}

    @PostMapping("/{id}/pay")
    Object pay(Authentication a, @PathVariable UUID id, @RequestBody Pay body) {
        return Map.of("url", payments.start(AuthController.id(a), id, body != null && body.agree()));
    }

    @PostMapping("/{id}/cancel")
    Object cancel(Authentication a, @PathVariable UUID id) {
        orders.cancelByBuyer(AuthController.id(a), id);
        return AuthController.message("Заказ отменён");
    }
}

/**
 * Приём подтверждений платёжной службы (ТЗ 4.7.3–4.7.5). Адрес исключён из CSRF-проверки
 * и защищён подписью HMAC-SHA256 в заголовке X-Signature (ТЗ 5.3.3).
 */
@RestController
class PaymentCallbackController {
    private final Payments payments;

    PaymentCallbackController(Payments payments) { this.payments = payments; }

    @PostMapping(value = "/api/payments/callback", consumes = "application/json")
    ResponseEntity<?> callback(@RequestBody String body, @RequestHeader(value = "X-Signature", required = false) String signature) {
        Payments.Result result = payments.confirm(body, signature);
        return ResponseEntity.ok(Map.of("status", result.status(), "message", result.message()));
    }
}
