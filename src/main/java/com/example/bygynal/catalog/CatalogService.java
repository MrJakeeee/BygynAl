package com.example.bygynal.catalog;

import com.example.bygynal.order.OrderSettings;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import com.example.bygynal.common.PageResult;

/**
 * Каталог (ТЗ 4.5): активные предложения с доступными порциями. Набор пропадает из каталога, когда его нельзя
 * забронировать: снят, распродан, заведение заблокировано (4.3.3) или до конца выдачи осталось меньше
 * {@code app.orders.booking-stop-minutes}.
 */
@Service
public class CatalogService {
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");
    private static final String COLUMNS = """
            select o.id, o.title, o.composition, o.allergens, o.price, o.original_price, o.remaining, o.total_portions,
                   o.pickup_date, o.pickup_start, o.pickup_end, o.withdrawn,
                   e.name as establishment_name, e.address, e.place_type, e.phone as establishment_phone,
                   e.opening_hours as establishment_hours, e.description as establishment_description, e.blocked,
                   c.id as category_id, c.name as category_name, c.icon as category_icon,
                   (select op.image_id from offer_photos op where op.offer_id = o.id order by op.sort_order limit 1) as image_id
              from offers o
              join establishments e on e.id = o.establishment_id
              join categories c on c.id = o.category_id
            """;
    private final JdbcTemplate jdbc;
    private final java.time.Clock clock;
    private final OrderSettings settings;

    public CatalogService(JdbcTemplate jdbc, java.time.Clock clock, OrderSettings settings) {
        this.jdbc = jdbc; this.clock = clock; this.settings = settings;
    }

    public int maxQuantity() { return settings.maxQuantity; }

    /** Последний момент, когда набор ещё можно забронировать: позже этого конец выдачи сегодня. */
    private java.time.LocalDateTime cutoff() {
        return java.time.LocalDateTime.now(clock).plusMinutes(settings.bookingStopMinutes);
    }

    /** Условие «предложение можно купить сейчас» для SQL; параметры — дата и время отсечки. */
    private static final String SELLABLE = """
             where o.withdrawn = false and e.blocked = false and o.remaining > 0
               and (o.pickup_date > ? or (o.pickup_date = ? and o.pickup_end > ?))
            """;

    /** Условия поиска в каталоге; пустые значения не ограничивают выборку. */
    public record Filter(String query, String type, UUID category, BigDecimal min, BigDecimal max, LocalTime until, String sort) {}

    private record Where(String sql, List<Object> args) {}

    private Where where(Filter f) {
        StringBuilder sql = new StringBuilder(SELLABLE);
        var cut = cutoff();
        List<Object> args = new ArrayList<>(List.of(cut.toLocalDate(), cut.toLocalDate(), cut.toLocalTime()));
        if (f.query() != null && !f.query().isBlank()) {
            sql.append(" and lower(concat_ws(' ', o.title, o.composition, e.name, e.address, c.name)) like ? escape '\\'");
            args.add("%" + escapeLike(f.query().trim().toLowerCase(Locale.ROOT)) + "%");
        }
        if (f.type() != null && !f.type().isBlank()) {
            sql.append(" and e.place_type = ?");
            args.add(f.type().trim());
        }
        if (f.category() != null) {
            sql.append(" and o.category_id = ?");
            args.add(f.category());
        }
        if (f.min() != null) {
            sql.append(" and o.price >= ?");
            args.add(f.min());
        }
        if (f.max() != null) {
            sql.append(" and o.price <= ?");
            args.add(f.max());
        }
        if (f.until() != null) {
            sql.append(" and o.pickup_start <= ?");
            args.add(f.until());
        }
        return new Where(sql.toString(), args);
    }

    private static String order(String sort) {
        return switch (sort == null ? "time" : sort) {
            case "price" -> " order by o.price asc, o.pickup_date asc, o.pickup_start asc, o.id";
            case "discount" -> " order by ((o.original_price - o.price) / o.original_price) desc, o.pickup_date asc, o.pickup_start asc, o.id";
            default -> " order by o.pickup_date asc, o.pickup_start asc, o.id";
        };
    }

    /** Все подходящие наборы (для API каталога). */
    public List<Offer> search(Filter f) {
        Where w = where(f);
        return jdbc.query(COLUMNS + w.sql() + order(f.sort()), this::mapOffer, w.args().toArray());
    }

    /** Одна страница каталога для главной страницы. */
    public PageResult<Offer> page(Filter f, Integer page, int size) {
        Where w = where(f);
        long total = jdbc.queryForObject("select count(*) from offers o join establishments e on e.id = o.establishment_id join categories c on c.id = o.category_id"
            + w.sql(), Long.class, w.args().toArray());
        return PageResult.of(PageResult.pageNumber(page), size, total, (limit, offset) -> {
            List<Object> args = new ArrayList<>(w.args());
            args.add(limit); args.add(offset);
            return jdbc.query(COLUMNS + w.sql() + order(f.sort()) + " limit ? offset ?", this::mapOffer, args.toArray());
        });
    }

    // ---------- главная страница ----------

    /** Категория с числом наборов, которые можно купить сейчас. */
    public record CategoryCount(UUID id, String name, String icon, long offers) {}

    public List<CategoryCount> categoryCounts() {
        Where w = where(new Filter(null, null, null, null, null, null, null));
        return jdbc.query("""
            select c.id, c.name, c.icon, (select count(*) from offers o join establishments e on e.id = o.establishment_id"""
            + w.sql() + """
             and o.category_id = c.id) as offers
              from categories c where c.active = true order by c.sort_order, c.name""",
            (rs, n) -> new CategoryCount(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("icon"), rs.getLong("offers")),
            w.args().toArray());
    }

    /** «Успей забрать»: сегодняшние наборы, бронирование которых закрывается раньше всех. */
    public List<Offer> endingSoon(int limit) {
        Where w = where(new Filter(null, null, null, null, null, null, null));
        List<Object> args = new ArrayList<>(w.args());
        args.add(LocalDate.now(clock)); args.add(limit);
        return jdbc.query(COLUMNS + w.sql() + " and o.pickup_date = ? order by o.pickup_end asc, o.remaining asc, o.id limit ?", this::mapOffer, args.toArray());
    }

    /** Набор с самой большой скидкой среди доступных. */
    public Offer bestDeal() {
        List<Offer> found = search(new Filter(null, null, null, null, null, null, "discount"));
        return found.isEmpty() ? null : found.get(0);
    }

    /** Итоги сервиса для главной: сколько порций спасено, сколько заведений и сколько сэкономили покупатели. */
    public record Highlights(long savedPortions, long partners, BigDecimal savedMoney, long availableNow) {}

    public Highlights highlights() {
        var r = jdbc.queryForMap("""
            select coalesce(sum(o.quantity), 0) as portions,
                   coalesce(sum((f.original_price - f.price) * o.quantity), 0) as saved
              from orders o join offers f on f.id = o.offer_id where o.status = 'ISSUED'""");
        long partners = jdbc.queryForObject("select count(*) from establishments e where e.blocked = false and exists (select 1 from offers o where o.establishment_id = e.id)", Long.class);
        Where w = where(new Filter(null, null, null, null, null, null, null));
        long available = jdbc.queryForObject("select count(*) from offers o join establishments e on e.id = o.establishment_id join categories c on c.id = o.category_id" + w.sql(),
            Long.class, w.args().toArray());
        return new Highlights(((Number) r.get("portions")).longValue(), partners, (BigDecimal) r.get("saved"), available);
    }

    /** Заведения-партнёры: больше всего выданных заказов — первыми. */
    public record Partner(String name, String type, String address) {}

    public List<Partner> partners(int limit) {
        return jdbc.query("""
            select e.name, e.place_type, e.address,
                   (select count(*) from orders o join offers f on f.id = o.offer_id where f.establishment_id = e.id and o.status = 'ISSUED') as issued
              from establishments e
             where e.blocked = false and exists (select 1 from offers o where o.establishment_id = e.id)
             order by issued desc, e.name limit ?""",
            (rs, n) -> new Partner(rs.getString("name"), rs.getString("place_type"), rs.getString("address")), limit);
    }

    public Offer findById(UUID id) {
        List<Offer> found = jdbc.query(COLUMNS + " where o.id = ? and e.blocked = false", this::mapOffer, id);
        return found.isEmpty() ? null : found.get(0);
    }

    public List<String> categories() {
        var cut = cutoff();
        return jdbc.queryForList("select distinct e.place_type from offers o join establishments e on e.id = o.establishment_id"
            + SELLABLE + " and e.place_type is not null and e.place_type <> '' order by e.place_type",
            String.class, cut.toLocalDate(), cut.toLocalDate(), cut.toLocalTime());
    }

    public Photo photo(UUID offerId) {
        return jdbc.query("""
            select i.content_type, i.data
              from offers o
              join offer_photos op on op.offer_id = o.id
              join images i on i.id = op.image_id
             where o.id = ?
             order by op.sort_order
             limit 1
            """, rs -> rs.next() ? new Photo(rs.getString("content_type"), rs.getBytes("data")) : null, offerId);
    }

    private Offer mapOffer(ResultSet rs, int row) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        UUID imageId = rs.getObject("image_id", UUID.class);
        // Окно выдачи сохранено в предложении (часы работы заведения на момент размещения).
        LocalTime start = rs.getObject("pickup_start", LocalTime.class);
        LocalTime end = rs.getObject("pickup_end", LocalTime.class);
        LocalDate date = rs.getObject("pickup_date", LocalDate.class);
        var cut = cutoff();
        boolean bookable = !rs.getBoolean("withdrawn") && !rs.getBoolean("blocked") && rs.getInt("remaining") > 0
            && (date.isAfter(cut.toLocalDate()) || (date.equals(cut.toLocalDate()) && end.isAfter(cut.toLocalTime())));
        return new Offer(id, rs.getString("title"),
            rs.getString("establishment_name") + " · " + rs.getString("address"),
            rs.getString("place_type"), rs.getString("composition"), rs.getString("allergens"),
            rs.getBigDecimal("price"), rs.getBigDecimal("original_price"), rs.getInt("remaining"), rs.getInt("total_portions"),
            rs.getObject("pickup_date", LocalDate.class),
            start.format(TIME_FORMAT),
            end.format(TIME_FORMAT),
            imageId == null ? null : "/api/catalog/" + id + "/image",
            rs.getString("establishment_name"), rs.getString("address"), rs.getString("establishment_phone"),
            rs.getString("establishment_hours"), rs.getString("establishment_description"), bookable,
            rs.getObject("category_id", UUID.class), rs.getString("category_name"), rs.getString("category_icon"),
            LocalDateTime.of(date, end).minusMinutes(settings.bookingStopMinutes));
    }

    private String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    public record Offer(UUID id, String title, String place, String type, String composition, String allergens,
                        BigDecimal price, BigDecimal original, int remaining, int totalPortions, LocalDate pickupDate,
                        String start, String end, String imageUrl,
                        String placeName, String address, String phone, String hours, String description, boolean bookable,
                        UUID categoryId, String categoryName, String categoryIcon,
                        /** Когда закрывается бронирование (время Бишкека): для обратного отсчёта на главной. */
                        LocalDateTime bookingUntil) {
        @JsonProperty("discount")
        public int discount() {
            return original.subtract(price).multiply(BigDecimal.valueOf(100))
                .divide(original, 0, RoundingMode.DOWN).intValue(); // как в кабинете заведения: скидку не завышаем
        }
    }

    public record Photo(String contentType, byte[] data) {}
}
