package com.example.bygynal.offer;

import com.example.bygynal.category.Categories;
import com.example.bygynal.common.Forms;
import com.example.bygynal.common.PageResult;
import com.example.bygynal.common.ApiError;
import com.example.bygynal.common.Images;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * ТЗ 4.4. Предложения заведения: размещение, изменение и снятие с продажи.
 *
 * В базе храним только признак «снято» (withdrawn). Остальные статусы вычисляем при чтении:
 * «Завершено» — окно выдачи уже прошло, «Распродано» — порций не осталось, иначе «Активно».
 * Поэтому для статуса «Завершено» не нужен фоновый процесс: он всегда соответствует текущему времени.
 */
@Service
public class Offers {
    static final ZoneId BISHKEK = ZoneId.of("Asia/Bishkek");
    static final int MAX_PHOTOS = 3;
    static final BigDecimal MAX_PRICE = new BigDecimal("100000");
    /** Окно выдачи набора (ТЗ 4.4.3): от 30 минут до 4 часов в пределах часов работы заведения. */
    static final int MIN_WINDOW_MINUTES = 30, MAX_WINDOW_MINUTES = 240;
    /** Набор размещают на ближайшие дни: остатки еды не планируют на месяцы вперёд. */
    static final int MAX_DAYS_AHEAD = 7;
    /** Самая большая скидка: при 99 % это уже не продажа остатков, а скорее ошибка ввода. */
    static final int MAX_DISCOUNT_PERCENT = 90;

    private final JdbcTemplate jdbc;
    private final Images images;
    private final Clock clock;
    private final Categories categories;

    /** Часы приложения (TimeConfig); в тестах их можно подменить. */
    public Offers(JdbcTemplate jdbc, Images images, Clock clock, Categories categories) {
        this.jdbc = jdbc; this.images = images; this.clock = clock; this.categories = categories;
    }

    /** Поля формы приходят строками: так мы сами проверяем их и показываем понятные ошибки на русском. */
    public record Form(String title, String composition, String allergens, String originalPrice, String price,
                       String portions, String pickupDate, String pickupStart, String pickupEnd, String categoryId) {}

    public enum Status {
        ACTIVE("Активно"), SOLD_OUT("Распродано"), WITHDRAWN("Снято"), FINISHED("Завершено");
        public final String title;
        Status(String title) { this.title = title; }
    }

    public record View(UUID id, UUID establishmentId, String title, String composition, String allergens,
                       BigDecimal originalPrice, BigDecimal price, int totalPortions, int remaining,
                       LocalDate pickupDate, LocalTime pickupStart, LocalTime pickupEnd,
                       Status status, List<UUID> photoIds, UUID categoryId, String categoryName, String categoryIcon) {
        /** Продано порций: всё, что уже ушло из остатка (оплаченные и забронированные заказы). */
        public int sold() { return totalPortions - remaining; }
        /** Процент скидки считается автоматически (ТЗ 4.4.2), округляем вниз. */
        public int discount() {
            return originalPrice.subtract(price).multiply(BigDecimal.valueOf(100))
                .divide(originalPrice, 0, RoundingMode.DOWN).intValue();
        }
        public boolean editable() { return status == Status.ACTIVE || status == Status.SOLD_OUT; }
        public boolean priceAndDateLocked() { return sold() > 0; }
    }

    // ---------- чтение ----------

    private static final String SELECT = """
        select o.*, e.opening_hours as establishment_hours, c.name as category_name, c.icon as category_icon
          from offers o join establishments e on e.id = o.establishment_id join categories c on c.id = o.category_id""";

    public List<View> forEstablishment(UUID establishmentId) {
        return jdbc.query(SELECT + " where o.establishment_id = ? order by o.pickup_date desc, o.pickup_start desc",
            mapper(), establishmentId);
    }

    /** Предложения заведения постранично: сначала ближайшие по дате выдачи. */
    public PageResult<View> pageForEstablishment(UUID establishmentId, Integer page, int size) {
        long total = jdbc.queryForObject("select count(*) from offers where establishment_id = ?", Long.class, establishmentId);
        return PageResult.of(PageResult.pageNumber(page), size, total,
            (limit, offset) -> jdbc.query(SELECT + " where o.establishment_id = ? order by o.pickup_date desc, o.pickup_start desc, o.id limit ? offset ?",
                mapper(), establishmentId, limit, offset));
    }

    /** Число активных предложений заведения (доступны покупателям сейчас). */
    public long activeCount(UUID establishmentId) {
        LocalDateTime now = LocalDateTime.now(clock);
        return jdbc.queryForObject("""
            select count(*) from offers where establishment_id = ? and withdrawn = false and remaining > 0
               and (pickup_date > ? or (pickup_date = ? and pickup_end > ?))""", Long.class,
            establishmentId, now.toLocalDate(), now.toLocalDate(), now.toLocalTime());
    }

    /** Предложение своего заведения. Чужое — как будто его нет (404), чтобы не раскрывать чужие данные. */
    public View get(UUID establishmentId, UUID offerId) {
        return jdbc.query(SELECT + " where o.id = ? and o.establishment_id = ?", mapper(), offerId, establishmentId)
            .stream().findFirst().orElseThrow(() -> new ApiError(404, "Предложение не найдено"));
    }

    private RowMapper<View> mapper() {
        LocalDateTime now = LocalDateTime.now(clock);
        return (rs, n) -> {
            UUID id = rs.getObject("id", UUID.class);
            int remaining = rs.getInt("remaining");
            LocalDate date = rs.getObject("pickup_date", LocalDate.class);
            // Окно выдачи задаёт сотрудник в каждом предложении (ТЗ 4.4.3). После первой продажи оно не меняется,
            // и смена часов работы заведения его тоже не трогает: покупатели уже оплатили заказы на это время.
            LocalTime start = rs.getObject("pickup_start", LocalTime.class);
            LocalTime end = rs.getObject("pickup_end", LocalTime.class);
            Status status = rs.getBoolean("withdrawn") ? Status.WITHDRAWN
                : !now.isBefore(LocalDateTime.of(date, end)) ? Status.FINISHED
                : remaining == 0 ? Status.SOLD_OUT : Status.ACTIVE;
            return new View(id, rs.getObject("establishment_id", UUID.class), rs.getString("title"),
                rs.getString("composition"), rs.getString("allergens"),
                rs.getBigDecimal("original_price"), rs.getBigDecimal("price"),
                rs.getInt("total_portions"), remaining, date, start, end,
                status, photoIds(id), rs.getObject("category_id", UUID.class), rs.getString("category_name"), rs.getString("category_icon"));
        };
    }

    private List<UUID> photoIds(UUID offerId) {
        return jdbc.queryForList("select image_id from offer_photos where offer_id = ? order by sort_order", UUID.class, offerId);
    }

    // ---------- размещение (ТЗ 4.4.1–4.4.3) ----------

    @Transactional
    public UUID create(UUID establishmentId, Form f, List<MultipartFile> photos) {
        return create(establishmentId, f, photos, null);
    }

    /**
     * Размещение, в том числе повтор прежнего набора ({@code copyFrom}): форма заполняется его данными,
     * а если новые фото не выбраны, берутся копии его фото. Повторять можно только набор своего заведения.
     */
    @Transactional
    public UUID create(UUID establishmentId, Form f, List<MultipartFile> photos, UUID copyFrom) {
        checkNotBlocked(establishmentId);
        View source = copyFrom == null ? null : get(establishmentId, copyFrom);
        Checked c = check(f);
        checkWindow(c, businessHours(establishmentId));
        checkPickupDate(c);
        UUID category = categories.requireForOffer(f.categoryId(), null);
        List<MultipartFile> files = present(photos);
        if (files.isEmpty() && (source == null || source.photoIds().isEmpty())) throw new ApiError(400, "Добавьте хотя бы одно фото набора");
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into offers (id, establishment_id, title, composition, allergens, original_price, price,
              total_portions, remaining, pickup_date, pickup_start, pickup_end, withdrawn, created_at, category_id)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, false, ?, ?)""",
            id, establishmentId, c.title, c.composition, c.allergens, c.originalPrice, c.price,
            c.portions, c.portions, c.date, c.start, c.end, Timestamp.from(clock.instant()), category);
        if (!files.isEmpty()) savePhotos(id, files);
        else copyPhotos(source.photoIds(), id);
        return id;
    }

    // ---------- изменение (ТЗ 4.4.4–4.4.5) ----------

    @Transactional
    public void update(UUID establishmentId, UUID offerId, Form f, List<MultipartFile> photos) {
        lock(establishmentId, offerId);
        View old = get(establishmentId, offerId);
        if (!old.editable()) throw new ApiError(409, "Снятое или завершённое предложение изменить нельзя");
        checkNotBlocked(establishmentId);
        Checked c = check(f);
        UUID category = categories.requireForOffer(f.categoryId(), old.categoryId());
        int sold = old.sold();
        if (sold > 0) {
            // После первой продажи покупатели уже заплатили по этой цене и рассчитывают на это время.
            // Окно не сверяем с текущими часами работы: они могли измениться уже после продажи.
            boolean changed = c.price.compareTo(old.price()) != 0 || c.originalPrice.compareTo(old.originalPrice()) != 0
                || !c.date.equals(old.pickupDate()) || !c.start.equals(old.pickupStart()) || !c.end.equals(old.pickupEnd());
            if (changed) throw new ApiError(409, "После первой продажи нельзя менять цену, дату и время выдачи");
            if (c.portions < sold) throw new ApiError(409, "Нельзя сделать порций меньше, чем уже продано: " + sold);
        } else {
            checkWindow(c, businessHours(establishmentId));
            boolean moved = !c.date.equals(old.pickupDate()) || !c.start.equals(old.pickupStart()) || !c.end.equals(old.pickupEnd());
            if (moved) checkPickupDate(c);
        }
        jdbc.update("""
            update offers set title = ?, composition = ?, allergens = ?, original_price = ?, price = ?,
              total_portions = ?, remaining = ?, pickup_date = ?, pickup_start = ?, pickup_end = ?, category_id = ?
            where id = ?""",
            c.title, c.composition, c.allergens, c.originalPrice, c.price,
            c.portions, c.portions - sold, c.date, c.start, c.end, category, offerId);
        List<MultipartFile> files = present(photos);
        if (!files.isEmpty()) {
            // Новые фото заменяют старые целиком.
            List<UUID> oldPhotos = photoIds(offerId);
            jdbc.update("delete from offer_photos where offer_id = ?", offerId);
            oldPhotos.forEach(images::delete);
            savePhotos(offerId, files);
        }
    }

    // ---------- снятие с продажи (ТЗ 4.4.6) ----------

    @Transactional
    public void withdraw(UUID establishmentId, UUID offerId) {
        lock(establishmentId, offerId);
        View old = get(establishmentId, offerId);
        if (old.status() == Status.WITHDRAWN) throw new ApiError(409, "Предложение уже снято с продажи");
        if (old.status() == Status.FINISHED) throw new ApiError(409, "Окно выдачи уже прошло");
        // Новые продажи останавливаются; уже оплаченные заказы остаются в силе и выдаются как обычно.
        jdbc.update("update offers set withdrawn = true where id = ?", offerId);
    }

    /** Администратор снимает любое предложение с указанием причины (ТЗ 4.15.3). Оплаченные заказы остаются в силе. */
    @Transactional
    public void withdrawByAdmin(UUID offerId, String reason) {
        if (reason == null || reason.isBlank()) throw new ApiError(400, "Укажите причину снятия");
        if (reason.trim().length() > 300) throw new ApiError(400, "Причина — не длиннее 300 символов");
        int changed = jdbc.update("update offers set withdrawn = true, withdraw_reason = ? where id = ? and withdrawn = false", reason.trim(), offerId);
        if (changed == 0) {
            Integer exists = jdbc.queryForObject("select count(*) from offers where id = ?", Integer.class, offerId);
            throw exists != null && exists > 0 ? new ApiError(409, "Предложение уже снято с продажи") : new ApiError(404, "Предложение не найдено");
        }
    }

    /** Заблокированное заведение не размещает и не меняет предложения (ТЗ 4.3.3). */
    private void checkNotBlocked(UUID establishmentId) {
        Boolean blocked = jdbc.query("select blocked from establishments where id = ?", rs -> rs.next() ? rs.getBoolean(1) : null, establishmentId);
        if (Boolean.TRUE.equals(blocked)) throw new ApiError(403, "Заведение заблокировано администратором. Обратитесь в поддержку сервиса");
    }

    /**
     * Блокируем строку до конца транзакции: бронирование уменьшает remaining,
     * и без блокировки изменение количества порций могло бы потерять чужую продажу.
     */
    private void lock(UUID establishmentId, UUID offerId) {
        List<UUID> found = jdbc.queryForList("select id from offers where id = ? and establishment_id = ? for update",
            UUID.class, offerId, establishmentId);
        if (found.isEmpty()) throw new ApiError(404, "Предложение не найдено");
    }

    /**
     * Копии фото прежнего набора. Копируем данные, а не ссылки: при замене фото у одного набора
     * старые удаляются, и у другого набора они пропасть не должны.
     */
    private void copyPhotos(List<UUID> photoIds, UUID offerId) {
        int order = 1;
        for (UUID photo : photoIds) {
            UUID imageId = UUID.randomUUID();
            jdbc.update("insert into images (id, content_type, data, created_at) select ?, content_type, data, ? from images where id = ?",
                imageId, Timestamp.from(clock.instant()), photo);
            jdbc.update("insert into offer_photos (offer_id, sort_order, image_id) values (?, ?, ?)", offerId, order++, imageId);
        }
    }

    private void savePhotos(UUID offerId, List<MultipartFile> files) {
        int order = 1; // в БД порядок фото — от 1 до 3
        for (MultipartFile file : files) {
            UUID imageId = images.save(file);
            jdbc.update("insert into offer_photos (offer_id, sort_order, image_id) values (?, ?, ?)", offerId, order++, imageId);
        }
    }

    private static List<MultipartFile> present(List<MultipartFile> photos) {
        List<MultipartFile> files = photos == null ? List.of() : photos.stream().filter(Images::present).toList();
        if (files.size() > MAX_PHOTOS) throw new ApiError(400, "Можно загрузить не больше 3 фото");
        return files;
    }

    // ---------- проверка формы ----------

    /** Проверенные и приведённые к нужным типам данные формы. */
    private record Checked(String title, String composition, String allergens, BigDecimal originalPrice,
                           BigDecimal price, int portions, LocalDate date, LocalTime start, LocalTime end) {}

    private Checked check(Form f) {
        String title = Forms.required(f.title(), 120, "Укажите название набора", "Название — не длиннее 120 символов");
        String composition = Forms.required(f.composition(), 1000, "Укажите состав набора", "Состав — не длиннее 1000 символов");
        String allergens = Forms.optional(f.allergens(), 300, "Аллергены — не длиннее 300 символов");
        BigDecimal original = money(f.originalPrice(), "Укажите исходную цену");
        BigDecimal price = money(f.price(), "Укажите цену со скидкой");
        if (price.compareTo(original) >= 0) throw new ApiError(400, "Цена со скидкой должна быть ниже исходной цены");
        BigDecimal minPrice = original.multiply(BigDecimal.valueOf(100 - MAX_DISCOUNT_PERCENT)).divide(BigDecimal.valueOf(100));
        if (price.compareTo(minPrice) < 0) throw new ApiError(400, "Скидка — не больше " + MAX_DISCOUNT_PERCENT + " %");
        int portions;
        try { portions = Integer.parseInt(Objects.requireNonNullElse(f.portions(), "").trim()); }
        catch (NumberFormatException e) { throw new ApiError(400, "Укажите количество порций числом"); }
        if (portions < 1 || portions > 100) throw new ApiError(400, "Количество порций — от 1 до 100");
        LocalDate date;
        try {
            date = LocalDate.parse(Objects.requireNonNullElse(f.pickupDate(), "").trim());
        } catch (DateTimeParseException e) { throw new ApiError(400, "Укажите дату выдачи"); }
        LocalTime start = time(f.pickupStart(), "Укажите начало выдачи");
        LocalTime end = time(f.pickupEnd(), "Укажите окончание выдачи");
        return new Checked(title, composition, allergens, original, price, portions, date, start, end);
    }

    private static LocalTime time(String value, String emptyMessage) {
        String s = Forms.trim(value);
        if (s == null) throw new ApiError(400, emptyMessage);
        try { return LocalTime.parse(s.length() > 5 ? s.substring(0, 5) : s); }
        catch (DateTimeParseException e) { throw new ApiError(400, "Время выдачи — в формате ЧЧ:ММ"); }
    }

    /** Окно выдачи (ТЗ 4.4.3): от 30 минут до 4 часов и в пределах часов работы заведения. */
    private static void checkWindow(Checked c, LocalTime[] hours) {
        if (!c.end.isAfter(c.start)) throw new ApiError(400, "Окончание выдачи должно быть позже начала");
        long minutes = Duration.between(c.start, c.end).toMinutes();
        if (minutes < MIN_WINDOW_MINUTES || minutes > MAX_WINDOW_MINUTES)
            throw new ApiError(400, "Окно выдачи — от 30 минут до 4 часов");
        if (c.start.isBefore(hours[0]) || c.end.isAfter(hours[1]))
            throw new ApiError(400, "Окно выдачи должно быть в часы работы заведения: " + hours[0] + "–" + hours[1]);
    }

    /** Начало окна — не раньше чем через 30 минут после размещения (ТЗ 4.4.3) и не дальше чем через 7 дней. */
    private void checkPickupDate(Checked c) {
        LocalDateTime now = LocalDateTime.now(clock);
        if (LocalDateTime.of(c.date, c.start).isBefore(now.plusMinutes(30)))
            throw new ApiError(400, "Начало выдачи — не раньше чем через 30 минут");
        if (c.date.isAfter(now.toLocalDate().plusDays(MAX_DAYS_AHEAD)))
            throw new ApiError(400, "Дата выдачи — не дальше чем через " + MAX_DAYS_AHEAD + " дней");
    }

    private LocalTime[] businessHours(UUID establishmentId) {
        String value=jdbc.query("select opening_hours from establishments where id=?", rs -> rs.next() ? rs.getString(1) : null, establishmentId);
        LocalTime[] hours=parseBusinessHours(value);
        if(hours==null) throw new ApiError(400,"Сначала укажите часы работы в настройках заведения");
        return hours;
    }

    private static LocalTime[] parseBusinessHours(String value) {
        if(value==null) return null;
        var matcher=java.util.regex.Pattern.compile("(?<!\\d)(\\d{1,2}):?(\\d{2})(?!\\d)").matcher(value);
        if(!matcher.find()) return null;
        String start=String.format(Locale.ROOT,"%02d:%02d",Integer.parseInt(matcher.group(1)),Integer.parseInt(matcher.group(2)));
        if(!matcher.find()) return null;
        String end=String.format(Locale.ROOT,"%02d:%02d",Integer.parseInt(matcher.group(1)),Integer.parseInt(matcher.group(2)));
        try {
            LocalTime open=LocalTime.parse(start), close=LocalTime.parse(end);
            return close.isAfter(open) ? new LocalTime[]{open,close} : null;
        } catch(DateTimeParseException e) { return null; }
    }

    /** Сумма в сомах: больше нуля, не больше двух знаков после запятой. Запятую тоже принимаем. */
    private static BigDecimal money(String value, String emptyMessage) {
        String s = Forms.trim(value);
        if (s == null) throw new ApiError(400, emptyMessage);
        BigDecimal v;
        try { v = new BigDecimal(s.replace(',', '.').replace(" ", "")); }
        catch (NumberFormatException e) { throw new ApiError(400, "Цена должна быть числом"); }
        if (v.signum() <= 0 || v.compareTo(MAX_PRICE) > 0) throw new ApiError(400, "Цена — от 0,01 до 100 000 сом");
        if (v.stripTrailingZeros().scale() > 2) throw new ApiError(400, "Цена — не больше двух знаков после запятой");
        return v.setScale(2, RoundingMode.UNNECESSARY);
    }
}
