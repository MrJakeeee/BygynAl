package com.example.bygynal.payment;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

/**
 * Приём подтверждений платёжной службы (ТЗ 4.7.3–4.7.5). Адрес исключён из CSRF-проверки
 * и защищён подписью HMAC-SHA256 в заголовке X-Signature (ТЗ 5.3.3).
 */
@RestController
public class PaymentCallbackController {
    private final Payments payments;

    public PaymentCallbackController(Payments payments) { this.payments = payments; }

    @PostMapping(value = "/api/payments/callback", consumes = "application/json")
    ResponseEntity<?> callback(@RequestBody String body, @RequestHeader(value = "X-Signature", required = false) String signature) {
        Payments.Result result = payments.confirm(body, signature);
        return ResponseEntity.ok(Map.of("status", result.status(), "message", result.message()));
    }
}
