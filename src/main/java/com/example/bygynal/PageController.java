package com.example.bygynal;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.ui.Model;
import org.springframework.security.core.Authentication;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.time.*;
import java.math.BigDecimal;

/** Страницы каталога, профиля, кабинета заведения и пользователей администратора. Общая шапка — в PageShell. */
@Controller
public class PageController {
    private final AuthService auth;
    private final JdbcTemplate jdbc;
    private final CatalogService catalog;
    private final Establishments establishments;
    private final Offers offers;
    private final Stats stats;
    private final java.time.Clock clock;
    public PageController(AuthService auth, JdbcTemplate jdbc, CatalogService catalog, Establishments establishments, Offers offers,
                          Stats stats, java.time.Clock clock) {
        this.auth=auth; this.jdbc=jdbc; this.catalog=catalog; this.establishments=establishments; this.offers=offers;
        this.stats=stats; this.clock=clock;
    }
    @GetMapping({"/", "/catalog"})
    String home(Model model, @RequestParam(defaultValue="") String q, @RequestParam(defaultValue="") String type,
        @RequestParam(required=false) BigDecimal min, @RequestParam(required=false) BigDecimal max,
        @RequestParam(required=false) LocalTime until, @RequestParam(defaultValue="time") String sort) {
        if ((min != null && min.signum() < 0) || (max != null && max.signum() < 0) ||
            (min != null && max != null && min.compareTo(max) > 0)) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "Проверьте диапазон цены");
        }
        model.addAttribute("offers",catalog.search(q,type,min,max,until,sort));
        model.addAttribute("types",catalog.categories()); model.addAttribute("q",q); model.addAttribute("type",type);
        model.addAttribute("min",min); model.addAttribute("max",max); model.addAttribute("until",until); model.addAttribute("sort",sort);
        return "home";
    }
    @GetMapping({"/offers/{id}", "/catalog/{id}"})
    String offerDetails(@PathVariable UUID id, Model model) {
        CatalogService.Offer offer = catalog.findById(id);
        if (offer == null) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        model.addAttribute("offer", offer);
        model.addAttribute("maxQuantity", Math.max(1, Math.min(offer.remaining(), catalog.maxQuantity())));
        return "offer-details";
    }
    @GetMapping({"/login", "/register", "/forgot"})
    String login(Model model, jakarta.servlet.http.HttpServletRequest request) {
        model.addAttribute("authPage", request.getRequestURI().substring(1)); return "auth";
    }
    @GetMapping("/profile") String profile(Model model, Authentication authentication) {
        UserAccount u=auth.user(AuthController.id(authentication));
        if("USER".equals(u.role)) model.addAttribute("buyerStats",stats.buyer(u.id));
        return "profile";
    }
    // ---------- Кабинет сотрудника заведения (ТЗ 4.3, 4.4) ----------
    private UUID placeId(Authentication authentication) {return auth.user(AuthController.id(authentication)).establishmentId;}
    /** Кабинет заведения (4.14): предложения с остатком и статусом, статистика за период (11.1). */
    @GetMapping("/seller") String seller(Model model, Authentication authentication, @RequestParam(defaultValue="today") String period) {
        UUID placeId=placeId(authentication);
        var list=placeId==null ? List.<Offers.View>of() : offers.forEstablishment(placeId);
        model.addAttribute("place",placeId==null ? null : establishments.find(placeId).orElse(null));
        model.addAttribute("placeBlocked",placeId!=null && Boolean.TRUE.equals(jdbc.queryForObject("select blocked from establishments where id = ?",Boolean.class,placeId)));
        model.addAttribute("offers",list);
        model.addAttribute("activeCount",list.stream().filter(o->o.status()==Offers.Status.ACTIVE).count());
        LocalDate today=LocalDate.now(clock);
        LocalDate from=switch(period) {case "week" -> today.minusDays(6); case "month" -> today.minusDays(29); default -> today;};
        model.addAttribute("period",Set.of("week","month").contains(period) ? period : "today");
        if(placeId!=null) model.addAttribute("stats",stats.establishment(placeId,from,today));
        // Сколько оплаченных заказов у каждого предложения: от этого зависит, можно ли отменить предложение с возвратом (4.4.7).
        Map<UUID,Integer> paid=new HashMap<>();
        if(placeId!=null) jdbc.query("select o.offer_id, count(*) from orders o join offers f on f.id=o.offer_id where f.establishment_id=? and o.status='PAID' group by o.offer_id",
            rs -> {paid.put(rs.getObject(1,UUID.class),rs.getInt(2));}, placeId);
        model.addAttribute("paidOrders",paid);
        return "seller";
    }
    @GetMapping("/seller/establishment") String establishment(Model model, Authentication authentication) {
        UUID placeId=placeId(authentication);
        var place=placeId==null ? null : establishments.find(placeId).orElse(null);
        model.addAttribute("place",place);
        String[] hours=splitOpeningHours(place==null ? null : place.openingHours());
        model.addAttribute("openingStart",hours[0]); model.addAttribute("openingEnd",hours[1]);
        model.addAttribute("types",Establishments.TYPES);
        return "seller-establishment";
    }
    private String[] splitOpeningHours(String value) {
        String[] result={"", ""};
        if(value==null) return result;
        var matcher=java.util.regex.Pattern.compile("(?<!\\d)(\\d{1,2}):?(\\d{2})(?!\\d)").matcher(value);
        if(!matcher.find()) return result;
        int firstHour=Integer.parseInt(matcher.group(1)), firstMinute=Integer.parseInt(matcher.group(2));
        if(firstHour>23||firstMinute>59) return result;
        result[0]=String.format(java.util.Locale.ROOT,"%02d:%02d",firstHour,firstMinute);
        if(matcher.find()) {
            int secondHour=Integer.parseInt(matcher.group(1)), secondMinute=Integer.parseInt(matcher.group(2));
            if(secondHour<=23&&secondMinute<=59) result[1]=String.format(java.util.Locale.ROOT,"%02d:%02d",secondHour,secondMinute);
        }
        return result;
    }
    @GetMapping("/seller/offers/new") String newOffer(Model model, Authentication authentication) {
        UUID id=placeId(authentication); model.addAttribute("offer",null);
        model.addAttribute("place",id==null ? null : establishments.find(id).orElse(null)); return "seller-offer";
    }
    @GetMapping("/seller/offers/{id}") String editOffer(Model model, Authentication authentication, @PathVariable UUID id) {
        try {model.addAttribute("offer",offers.get(placeId(authentication),id));}
        catch(ApiError e) {throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);}
        UUID establishmentId=placeId(authentication);
        model.addAttribute("place",establishmentId==null ? null : establishments.find(establishmentId).orElse(null));
        return "seller-offer";
    }
    @GetMapping("/admin") String admin(Model model, @RequestParam(defaultValue="") String q,
        @RequestParam(defaultValue="") String role, @RequestParam(defaultValue="") String state) {
        String term="%"+q.toLowerCase(Locale.ROOT)+"%";
        var rows=jdbc.queryForList("select id,name,email,phone,role,blocked from app_users where (lower(name) like ? or lower(email) like ? or phone like ?) and (? = '' or role = ?) and (? = '' or blocked = ?) order by name limit 100", term,term,term,role,role,state,"blocked".equals(state));
        model.addAttribute("members",rows); model.addAttribute("q",q); model.addAttribute("selectedRole",role); model.addAttribute("state",state);
        model.addAttribute("counts",jdbc.queryForMap("select count(*) as total, count(case when role='USER' then 1 end) as buyers, count(case when role='SELLER' then 1 end) as sellers, count(case when role='ADMIN' then 1 end) as admins, count(case when blocked then 1 end) as blocked from app_users"));
        model.addAttribute("places",jdbc.queryForList("select id,name,address from establishments order by name limit 100"));
        return "admin";
    }
}
