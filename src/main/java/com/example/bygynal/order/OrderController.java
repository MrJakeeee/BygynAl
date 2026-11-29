package com.example.bygynal.order;

import com.example.bygynal.common.Web;
import com.example.bygynal.common.ApiError;
import com.example.bygynal.payment.Payments;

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
        Orders.Booked booked = orders.book(Web.userId(a), body.offerId(), body.quantity() == null ? 1 : body.quantity());
        return Map.of("id", booked.id(), "existing", booked.existing());
    }

    @GetMapping("/{id}")
    Object get(Authentication a, @PathVariable UUID id) {
        OrderView o = orders.forBuyer(Web.userId(a), id);
        return Map.of("id", o.id(), "number", o.number(), "status", o.status(), "statusTitle", o.status().title,
            "refund", o.refund(), "refundTitle", o.refund().title);
    }

    public record Pay(boolean agree) {}

    @PostMapping("/{id}/pay")
    Object pay(Authentication a, @PathVariable UUID id, @RequestBody Pay body) {
        return Map.of("url", payments.start(Web.userId(a), id, body != null && body.agree()));
    }

    @PostMapping("/{id}/cancel")
    Object cancel(Authentication a, @PathVariable UUID id) {
        orders.cancelByBuyer(Web.userId(a), id);
        return Web.message("Заказ отменён");
    }
}
