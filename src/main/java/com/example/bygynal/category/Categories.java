package com.example.bygynal.category;

import com.example.bygynal.common.ApiError;
import com.example.bygynal.common.Forms;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Категории наборов (выпечка, супы, десерты…). Список ведёт администратор: добавляет, переименовывает,
 * меняет иконку и порядок, скрывает. Скрытая категория не предлагается для новых наборов и не показывается
 * в фильтре каталога, но уже размещённые наборы сохраняют её.
 */
@Service
public class Categories {
    /** Иконки, из которых выбирает администратор: ключ — имя файла в /assets/categories. */
    public static final Map<String, String> ICONS = icons();

    private static Map<String, String> icons() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("croissant", "Круассан"); m.put("bread", "Колос"); m.put("sandwich", "Сэндвич"); m.put("meal", "Приборы");
        m.put("soup", "Суп"); m.put("salad", "Салат"); m.put("pizza", "Пицца"); m.put("chicken", "Курица");
        m.put("meat", "Мясо"); m.put("fish", "Рыба"); m.put("vegetables", "Овощи"); m.put("fruit", "Фрукты");
        m.put("cake", "Торт"); m.put("cookie", "Печенье"); m.put("icecream", "Мороженое"); m.put("coffee", "Кофе");
        m.put("drink", "Напиток"); m.put("dairy", "Молочное"); m.put("box", "Коробка");
        return java.util.Collections.unmodifiableMap(m);
    }

    /** Категория и число наборов в ней (всех и доступных сейчас в каталоге считает вызывающий). */
    public record Category(UUID id, String name, String icon, int sortOrder, boolean active, long offers) {}

    private static final RowMapper<Category> MAPPER = (rs, n) -> new Category(rs.getObject("id", UUID.class), rs.getString("name"),
        rs.getString("icon"), rs.getInt("sort_order"), rs.getBoolean("active"), rs.getLong("offers"));
    private static final String SELECT = """
        select c.id, c.name, c.icon, c.sort_order, c.active, (select count(*) from offers o where o.category_id = c.id) as offers
          from categories c""";

    private final JdbcTemplate jdbc;

    public Categories(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Все категории (для администратора) или только активные (для сотрудника и каталога), по порядку. */
    public List<Category> list(boolean activeOnly) {
        return jdbc.query(SELECT + (activeOnly ? " where c.active = true" : "") + " order by c.sort_order, c.name", MAPPER);
    }

    public Optional<Category> find(UUID id) {
        return id == null ? Optional.empty() : jdbc.query(SELECT + " where c.id = ?", MAPPER, id).stream().findFirst();
    }

    /** Категория для нового или изменённого набора: должна существовать и быть активной (кроме текущей категории набора). */
    public UUID requireForOffer(String value, UUID current) {
        UUID id;
        try { id = value == null || value.isBlank() ? null : UUID.fromString(value.trim()); }
        catch (IllegalArgumentException e) { id = null; }
        if (id == null) throw new ApiError(400, "Выберите категорию набора");
        Category c = find(id).orElseThrow(() -> new ApiError(400, "Выберите категорию набора"));
        if (!c.active() && !id.equals(current)) throw new ApiError(400, "Эта категория больше недоступна. Выберите другую");
        return id;
    }

    @Transactional
    public UUID create(String name, String icon) {
        String clean = name(name, null);
        UUID id = UUID.randomUUID();
        Integer next = jdbc.queryForObject("select coalesce(max(sort_order), 0) + 10 from categories where sort_order < 1000", Integer.class);
        jdbc.update("insert into categories (id, name, icon, sort_order, active) values (?, ?, ?, ?, true)", id, clean, icon(icon), next);
        return id;
    }

    @Transactional
    public void update(UUID id, String name, String icon, Integer sortOrder) {
        find(id).orElseThrow(() -> new ApiError(404, "Категория не найдена"));
        if (sortOrder != null && (sortOrder < 0 || sortOrder > 10000)) throw new ApiError(400, "Порядок — число от 0 до 10 000");
        jdbc.update("update categories set name = ?, icon = ?, sort_order = coalesce(?, sort_order) where id = ?", name(name, id), icon(icon), sortOrder, id);
    }

    @Transactional
    public void setActive(UUID id, boolean active) {
        Category c = find(id).orElseThrow(() -> new ApiError(404, "Категория не найдена"));
        if (!active && c.active() && list(true).size() == 1) throw new ApiError(409, "Должна остаться хотя бы одна доступная категория");
        jdbc.update("update categories set active = ? where id = ?", active, id);
    }

    /** Удалить можно только категорию без наборов; иначе её скрывают. */
    @Transactional
    public String delete(UUID id) {
        Category c = find(id).orElseThrow(() -> new ApiError(404, "Категория не найдена"));
        if (c.offers() > 0) throw new ApiError(409, "В категории есть наборы. Её можно только скрыть");
        if (c.active() && list(true).size() == 1) throw new ApiError(409, "Должна остаться хотя бы одна доступная категория");
        jdbc.update("delete from categories where id = ?", id);
        return c.name();
    }

    private String name(String value, UUID self) {
        String clean = Forms.required(value, 60, "Укажите название категории", "Название категории — не больше 60 символов");
        // Условие строится в Java: PostgreSQL не определяет тип параметра в «? is null».
        Integer same = self == null
            ? jdbc.queryForObject("select count(*) from categories where lower(name) = lower(?)", Integer.class, clean)
            : jdbc.queryForObject("select count(*) from categories where lower(name) = lower(?) and id <> ?", Integer.class, clean, self);
        if (same != null && same > 0) throw new ApiError(409, "Категория с таким названием уже есть");
        return clean;
    }

    private static String icon(String value) {
        if (value == null || !ICONS.containsKey(value)) throw new ApiError(400, "Выберите иконку из списка");
        return value;
    }
}
