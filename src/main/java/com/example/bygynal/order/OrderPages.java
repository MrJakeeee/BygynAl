package com.example.bygynal.order;

import com.example.bygynal.common.Web;
import com.example.bygynal.auth.AuthService;
import com.example.bygynal.common.ApiError;
import com.example.bygynal.common.PageResult;
import com.example.bygynal.common.QrCodes;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.*;

/** Страницы заказов покупателя (4.13) и сотрудника заведения (4.9, 4.14.2). */
@Controller
public class OrderPages {
    private final Orders orders;
    private final AuthService auth;
    private final QrCodes qr;
    private final Clock clock;
    private final OrderSettings settings;

    public OrderPages(Orders orders, AuthService auth, QrCodes qr, Clock clock, OrderSettings settings) {
        this.orders = orders; this.auth = auth; this.qr = qr; this.clock = clock; this.settings = settings;
    }

    // ---------- покупатель ----------

    @GetMapping("/orders")
    String list(Model model, Authentication a, @RequestParam(required = false) Integer page) {
        model.addAttribute("orders", orders.pageForBuyer(Web.userId(a), page, 10));
        return "orders";
    }

    /** Оформление и страница заказа: таймер брони, код и QR-код, статус возврата, кнопка отмены (4.6.5, 4.13.2). */
    @GetMapping("/orders/{id}")
    String order(@PathVariable UUID id, @RequestParam(required = false) String payment, Model model, Authentication a) {
        OrderView o;
        try { o = orders.forBuyer(Web.userId(a), id); }
        catch (ApiError e) { throw new ResponseStatusException(HttpStatus.NOT_FOUND); }
        var now = clock.instant();
        model.addAttribute("order", o);
        model.addAttribute("nowMillis", now.toEpochMilli());
        model.addAttribute("reservationActive", o.status() == OrderView.Status.AWAITING_PAYMENT && now.isBefore(o.reservedUntil()));
        model.addAttribute("canCancel", o.status() == OrderView.Status.AWAITING_PAYMENT
            || (o.status() == OrderView.Status.PAID && now.isBefore(o.windowStart())));
        model.addAttribute("payment", payment);
        return "order";
    }

    @GetMapping(value = "/orders/{id}/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    ResponseEntity<byte[]> qr(@PathVariable UUID id, Authentication a) {
        OrderView o;
        try { o = orders.forBuyer(Web.userId(a), id); }
        catch (ApiError e) { throw new ResponseStatusException(HttpStatus.NOT_FOUND); }
        if (o.status() != OrderView.Status.PAID) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(qr.png(o.qrText(), 260));
    }

    // ---------- сотрудник заведения ----------

    /** Заказы заведения на сегодня с фильтром по статусу (4.14.2). */
    @GetMapping("/seller/orders")
    String sellerOrders(@RequestParam(defaultValue = "") String status, @RequestParam(required = false) LocalDate day,
                        @RequestParam(required = false) Integer page, Model model, Authentication a) {
        UUID place = auth.user(Web.userId(a)).establishmentId;
        String filter = Set.of("PAID", "ISSUED", "CANCELLED", "EXPIRED").contains(status) ? status : "";
        LocalDate date = day == null ? LocalDate.now(clock) : day;
        model.addAttribute("orders", place == null ? new PageResult<OrderView>(List.of(), 1, 20, 0)
            : orders.pageForEstablishment(place, date, filter, page, 20));
        model.addAttribute("status", filter);
        model.addAttribute("day", date);
        return "seller-orders";
    }

    /** Страница выдачи: ввод кода или сканер QR-кода (4.9.1). */
    @GetMapping("/seller/issue")
    String issue(Model model) {
        model.addAttribute("maxFailures", settings.codeMaxFailures);
        return "seller-issue";
    }
}
