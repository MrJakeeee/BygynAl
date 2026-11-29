package com.example.bygynal.common;

import com.example.bygynal.config.TimeConfig;

import java.time.*;
import java.util.List;
import java.util.Map;

/**
 * Значения времени из JdbcTemplate.queryForList: PostgreSQL отдаёт timestamptz как java.sql.Timestamp,
 * H2 в тестах — как OffsetDateTime. Здесь они приводятся к одному виду.
 */
public final class Times {
    private Times() {}

    public static Instant instant(Object value) {
        if (value == null) return null;
        if (value instanceof java.sql.Timestamp t) return t.toInstant();
        if (value instanceof OffsetDateTime o) return o.toInstant();
        if (value instanceof ZonedDateTime z) return z.toInstant();
        if (value instanceof Instant i) return i;
        if (value instanceof LocalDateTime l) return l.atZone(TimeConfig.BISHKEK).toInstant();
        throw new IllegalArgumentException("Неизвестный тип времени: " + value.getClass());
    }

    /** Время по Бишкеку для показа пользователю (6.7.1). */
    public static LocalDateTime local(Object value) {
        Instant i = instant(value);
        return i == null ? null : LocalDateTime.ofInstant(i, TimeConfig.BISHKEK);
    }

    /** Дата из выборки: java.sql.Date (PostgreSQL) или LocalDate (H2). */
    public static LocalDate date(Object value) {
        if (value == null) return null;
        if (value instanceof java.sql.Date d) return d.toLocalDate();
        if (value instanceof LocalDate d) return d;
        throw new IllegalArgumentException("Неизвестный тип даты: " + value.getClass());
    }

    /** Время суток из выборки: java.sql.Time (PostgreSQL) или LocalTime (H2). */
    public static LocalTime time(Object value) {
        if (value == null) return null;
        if (value instanceof java.sql.Time t) return t.toLocalTime();
        if (value instanceof LocalTime t) return t;
        throw new IllegalArgumentException("Неизвестный тип времени суток: " + value.getClass());
    }

    /** Заменить в строках выборки значения времени на LocalDateTime по Бишкеку. */
    public static List<Map<String, Object>> localize(List<Map<String, Object>> rows, String... columns) {
        for (Map<String, Object> row : rows)
            for (String c : columns) row.put(c, local(row.get(c)));
        return rows;
    }
}
