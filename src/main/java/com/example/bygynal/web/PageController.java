package com.example.bygynal.web;

import com.example.bygynal.common.Web;
import com.example.bygynal.auth.AuthService;
import com.example.bygynal.auth.UserAccount;
import com.example.bygynal.catalog.CatalogService;
import com.example.bygynal.category.Categories;
import com.example.bygynal.common.ApiError;
import com.example.bygynal.common.PageResult;
import com.example.bygynal.establishment.Establishments;
import com.example.bygynal.offer.Offers;
import com.example.bygynal.order.OrderSettings;
import com.example.bygynal.stats.Stats;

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
    private final Categories categories;
    private final java.time.Clock clock;
    private final OrderSettings orderSettings;
    public PageController(AuthService auth, JdbcTemplate jdbc, CatalogService catalog, Establishments establishments, Offers offers,
                          Stats stats, java.time.Clock clock, Categories categories, OrderSettings orderSettings) {
        this.auth=auth; this.jdbc=jdbc; this.catalog=catalog; this.establishments=establishments; this.offers=offers;
        this.stats=stats; this.clock=clock; this.categories=categories; this.orderSettings=orderSettings;
    }
    /** Наборов на одной странице каталога. */
    static final int CATALOG_PAGE = 12;

    /** Главная (4.5): итоги сервиса, «Успей забрать», категории, каталог с фильтрами и постраничным выводом. */
    @GetMapping({"/", "/catalog"})
    String home(Model model, @RequestParam(defaultValue="") String q, @RequestParam(defaultValue="") String type,
        @RequestParam(defaultValue="") String category,
        @RequestParam(required=false) BigDecimal min, @RequestParam(required=false) BigDecimal max,
        @RequestParam(required=false) LocalTime until, @RequestParam(defaultValue="time") String sort,
        @RequestParam(required=false) Integer page) {
        if ((min != null && min.signum() < 0) || (max != null && max.signum() < 0) ||
            (min != null && max != null && min.compareTo(max) > 0)) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "Проверьте диапазон цены");
        }
        UUID categoryId=parseUuid(category);
        var filter=new CatalogService.Filter(q,type,categoryId,min,max,until,sort);
        model.addAttribute("offers",catalog.page(filter,page,CATALOG_PAGE));
        model.addAttribute("types",catalog.categories()); model.addAttribute("q",q); model.addAttribute("type",type);
        model.addAttribute("category",categoryId==null ? "" : categoryId.toString());
        model.addAttribute("categories",catalog.categoryCounts());
        model.addAttribute("min",min); model.addAttribute("max",max); model.addAttribute("until",until); model.addAttribute("sort",sort);
        boolean filtered=!q.isBlank()||!type.isBlank()||categoryId!=null||min!=null||max!=null||until!=null;
        model.addAttribute("filtered",filtered);
        model.addAttribute("pageAnchor","#catalog");
        // Блоки «зацепить» покупателя показываем на первой странице без фильтров.
        if(!filtered && PageResult.pageNumber(page)==1) {
            model.addAttribute("highlights",catalog.highlights());
            model.addAttribute("endingSoon",catalog.endingSoon(4));
            model.addAttribute("bestDeal",catalog.bestDeal());
            model.addAttribute("partners",catalog.partners(8));
        }
        return "home";
    }
    private static UUID parseUuid(String value) {
        try { return value==null||value.isBlank() ? null : UUID.fromString(value.trim()); }
        catch(IllegalArgumentException e) { return null; }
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
        UserAccount u=auth.user(Web.userId(authentication));
        if("USER".equals(u.role)) model.addAttribute("buyerStats",stats.buyer(u.id));
        return "profile";
    }
    // ---------- Кабинет сотрудника заведения (ТЗ 4.3, 4.4) ----------
    private UUID placeId(Authentication authentication) {return auth.user(Web.userId(authentication)).establishmentId;}
    /** Кабинет заведения (4.14): предложения с остатком и статусом, статистика за период (11.1). */
    @GetMapping("/seller") String seller(Model model, Authentication authentication, @RequestParam(defaultValue="today") String period,
                                         @RequestParam(required=false) Integer page) {
        UUID placeId=placeId(authentication);
        model.addAttribute("place",placeId==null ? null : establishments.find(placeId).orElse(null));
        model.addAttribute("placeBlocked",placeId!=null && Boolean.TRUE.equals(jdbc.queryForObject("select blocked from establishments where id = ?",Boolean.class,placeId)));
        PageResult<Offers.View> offerPage=placeId==null ? new PageResult<Offers.View>(List.of(),1,10,0) : offers.pageForEstablishment(placeId,page,10);
        model.addAttribute("offers",offerPage);
        model.addAttribute("activeCount",placeId==null ? 0 : offers.activeCount(placeId));
        LocalDate today=LocalDate.now(clock);
        LocalDate from=switch(period) {case "week" -> today.minusDays(6); case "month" -> today.minusDays(29); default -> today;};
        model.addAttribute("period",Set.of("week","month").contains(period) ? period : "today");
        model.addAttribute("from",from); model.addAttribute("to",today);
        if(placeId!=null) {
            model.addAttribute("stats",stats.establishment(placeId,from,today));
            // График продаж: за выбранный период, для «сегодня» — за последние 7 дней.
            model.addAttribute("days",stats.establishmentByDay(placeId,"today".equals(period) ? today.minusDays(6) : from,today));
            model.addAttribute("byCategory",stats.establishmentByCategory(placeId,from,today));
        }
        // Сколько оплаченных заказов у каждого предложения: от этого зависит, можно ли отменить предложение с возвратом (4.4.7).
        Map<UUID,Integer> paid=new HashMap<>();
        if(placeId!=null) jdbc.query("select o.offer_id, count(*) from orders o join offers f on f.id=o.offer_id where f.establishment_id=? and o.status='PAID' group by o.offer_id",
            rs -> {paid.put(rs.getObject(1,UUID.class),rs.getInt(2));}, placeId);
        model.addAttribute("paidOrders",paid);
        // Сотрудник отменяет предложение с оплаченными заказами не позднее чем за час до начала выдачи (4.4.7); позже — только администратор.
        LocalDateTime now=LocalDateTime.now(clock);
        Set<UUID> cancellable=new HashSet<>();
        for(var o : offerPage.items())
            if(now.isBefore(LocalDateTime.of(o.pickupDate(),o.pickupStart()).minusMinutes(orderSettings.offerCancelMinutes))) cancellable.add(o.id());
        model.addAttribute("cancellable",cancellable);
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
    /** Новое предложение; {@code from} — повтор прежнего набора: форма заполняется его данными, дата — сегодня. */
    @GetMapping("/seller/offers/new") String newOffer(Model model, Authentication authentication, @RequestParam(required=false) UUID from) {
        UUID id=placeId(authentication); model.addAttribute("offer",null);
        Offers.View copy=null;
        if(from!=null) {
            try {copy=offers.get(id,from);}
            catch(ApiError e) {throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);}
        }
        model.addAttribute("copy",copy);
        model.addAttribute("categories",categories.list(true));
        var place=id==null ? null : establishments.find(id).orElse(null);
        model.addAttribute("place",place);
        // По умолчанию — последние два часа работы: так обычно продают остатки дня.
        String[] hours=splitOpeningHours(place==null ? null : place.openingHours());
        if(!hours[0].isEmpty() && !hours[1].isEmpty()) {
            LocalTime open=LocalTime.parse(hours[0]), close=LocalTime.parse(hours[1]);
            LocalTime start=close.minusHours(2).isBefore(open) || close.minusHours(2).isAfter(close) ? open : close.minusHours(2);
            model.addAttribute("defaultStart",start); model.addAttribute("defaultEnd",close);
        }
        // При повторе — прежнее окно выдачи, если оно по-прежнему в часах работы.
        if(copy!=null && !hours[0].isEmpty() && !hours[1].isEmpty()
           && !copy.pickupStart().isBefore(LocalTime.parse(hours[0])) && !copy.pickupEnd().isAfter(LocalTime.parse(hours[1]))) {
            model.addAttribute("defaultStart",copy.pickupStart()); model.addAttribute("defaultEnd",copy.pickupEnd());
        }
        return "seller-offer";
    }
    @GetMapping("/seller/offers/{id}") String editOffer(Model model, Authentication authentication, @PathVariable UUID id) {
        Offers.View offer;
        try {offer=offers.get(placeId(authentication),id);}
        catch(ApiError e) {throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);}
        model.addAttribute("offer",offer);
        // Скрытая категория остаётся в списке, если набор уже в ней: сотрудник может её сохранить.
        model.addAttribute("categories",categories.list(false).stream().filter(c->c.active()||c.id().equals(offer.categoryId())).toList());
        UUID establishmentId=placeId(authentication);
        model.addAttribute("place",establishmentId==null ? null : establishments.find(establishmentId).orElse(null));
        return "seller-offer";
    }
    @GetMapping("/admin") String admin(Model model, @RequestParam(defaultValue="") String q,
        @RequestParam(defaultValue="") String role, @RequestParam(defaultValue="") String state, @RequestParam(required=false) Integer page) {
        String term="%"+q.toLowerCase(Locale.ROOT)+"%";
        String from=" from app_users where (lower(name) like ? or lower(email) like ? or phone like ?) and (? = '' or role = ?) and (? = '' or blocked = ?)";
        Object[] args={term,term,term,role,role,state,"blocked".equals(state)};
        long total=jdbc.queryForObject("select count(*)"+from,Long.class,args);
        model.addAttribute("members",PageResult.of(PageResult.pageNumber(page),20,total,(limit,offset)->{
            List<Object> a=new ArrayList<>(List.of(args)); a.add(limit); a.add(offset);
            return jdbc.queryForList("select id,name,email,phone,role,blocked"+from+" order by name, id limit ? offset ?",a.toArray());
        }));
        model.addAttribute("q",q); model.addAttribute("selectedRole",role); model.addAttribute("state",state);
        model.addAttribute("counts",jdbc.queryForMap("select count(*) as total, count(case when role='USER' then 1 end) as buyers, count(case when role='SELLER' then 1 end) as sellers, count(case when role='ADMIN' then 1 end) as admins, count(case when blocked then 1 end) as blocked from app_users"));
        model.addAttribute("places",jdbc.queryForList("select id,name,address from establishments order by name"));
        return "admin";
    }
}
