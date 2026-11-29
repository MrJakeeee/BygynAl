package com.example.bygynal.payment;

import com.example.bygynal.common.ApiError;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

/**
 * Страница оплаты учебной платёжной службы (ТЗ 3.5, 4.7.1). Данные карты вводятся только здесь
 * и не попадают в заказы сервиса (5.3.5).
 *
 * После оплаты служба отправляет магазину подписанное подтверждение. Учебная служба работает внутри
 * того же приложения, поэтому подтверждение передаётся вызовом того же обработчика, что и у адреса
 * POST /api/payments/callback, — с той же проверкой подписи и суммы. Реальный шлюз отправлял бы его по HTTP.
 */
@Controller
@RequestMapping("/pay")
public class TrainingPaymentController {
    private final TrainingPaymentGateway gateway;
    private final Payments payments;

    public TrainingPaymentController(TrainingPaymentGateway gateway, Payments payments) {
        this.gateway = gateway; this.payments = payments;
    }

    @GetMapping("/{id}")
    String page(@PathVariable UUID id, Model model) {
        var session = gateway.session(id).orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND));
        model.addAttribute("pay", session);
        return "pay";
    }

    @PostMapping("/{id}")
    String pay(@PathVariable UUID id, @RequestParam(defaultValue = "") String card, @RequestParam(defaultValue = "") String expiry,
               @RequestParam(defaultValue = "") String cvc, Model model) {
        var session = gateway.session(id).orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND));
        TrainingPaymentGateway.Callback callback;
        try {
            callback = gateway.pay(id, card, expiry, cvc);
        } catch (ApiError e) {
            model.addAttribute("pay", session);
            model.addAttribute("error", e.getMessage());
            return "pay";
        }
        Payments.Result result;
        try {
            result = payments.confirm(callback.body(), callback.signature());
        } catch (ApiError e) {
            result = new Payments.Result("rejected", e.getMessage());
        }
        // Возврат на сайт статус не меняет (4.7.3): страница заказа показывает статус из базы.
        String outcome = switch (result.status()) {
            case "paid", "duplicate" -> "success";
            case "refund" -> "late";
            default -> "failed";
        };
        return "redirect:/orders/" + session.orderId() + "?payment=" + outcome;
    }
}
