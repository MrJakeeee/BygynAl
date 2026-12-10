package com.example.bygynal.web;

import com.example.bygynal.admin.AdminPages;
import com.example.bygynal.auth.AuthService;
import com.example.bygynal.auth.UserAccount;
import com.example.bygynal.config.SecurityConfig;
import com.example.bygynal.order.OrderPages;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.web.servlet.error.BasicErrorController;
import org.springframework.security.core.Authentication;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import java.time.Clock;
import java.time.LocalDate;

/**
 * Общий макет страниц (ТЗ 8.1.2): текущий пользователь, его роль, сегодняшняя дата и раздел меню администратора.
 * Подключается только к контроллерам страниц (и к странице ошибки), чтобы не нагружать REST API лишними запросами.
 */
@ControllerAdvice(assignableTypes = {PageController.class, OrderPages.class, AdminPages.class, BasicErrorController.class})
public class PageShell {
    private final AuthService auth;
    private final Clock clock;

    public PageShell(AuthService auth, Clock clock) { this.auth = auth; this.clock = clock; }

    @ModelAttribute
    void shell(Model model, Authentication authentication, HttpServletRequest request) {
        UserAccount account = authentication != null && authentication.getPrincipal() instanceof SecurityConfig.Principal p ? auth.user(p.id()) : null;
        model.addAttribute("account", account);
        model.addAttribute("roleName", account == null ? "Гость" : switch (account.role) {
            case "SELLER" -> "Сотрудник заведения"; case "ADMIN" -> "Администратор"; default -> "Покупатель"; });
        model.addAttribute("today", LocalDate.now(clock));
        model.addAttribute("pageBase", pageBase(request));
        boolean admin = account != null && "ADMIN".equals(account.role);
        model.addAttribute("adminShell", admin);
        if (admin) {
            String path = request.getRequestURI();
            model.addAttribute("adminSection", switch (path) {
                case "/profile" -> "profile";
                case "/admin" -> "users";
                case "/admin/establishments" -> "establishments";
                case "/admin/offers" -> "offers";
                case "/admin/payments" -> "payments";
                case "/admin/stats" -> "stats";
                case "/admin/audit" -> "audit";
                case "/admin/categories" -> "categories";
                default -> "catalog";
            });
        }
    }

    /**
     * Адрес текущей страницы со всеми параметрами, кроме номера страницы, и «&» в конце:
     * пагинатор дописывает к нему page=N, и фильтры при переходе по страницам сохраняются.
     */
    static String pageBase(HttpServletRequest request) {
        StringBuilder sb = new StringBuilder(request.getRequestURI()).append('?');
        request.getParameterMap().forEach((name, values) -> {
            if ("page".equals(name)) return;
            for (String v : values) sb.append(encode(name)).append('=').append(encode(v)).append('&');
        });
        return sb.toString();
    }

    private static String encode(String s) { return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8); }
}
