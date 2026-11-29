package com.example.bygynal;

import java.time.*;
import java.util.List;
import java.util.Map;

/**
 * Значения времени из JdbcTemplate.queryForList: PostgreSQL отдаёт timestamptz как java.sql.Timestamp,
 * H2 в тестах — как OffsetDateTime. Здесь они приводятся к одному виду.
 */
final class Times {
    private Times() {}

    static Instant instant(Object value) {
        if (value == null) return null;
        if (value instanceof java.sql.Timestamp t) return t.toInstant();
        if (value instanceof OffsetDateTime o) return o.toInstant();
        if (value instanceof ZonedDateTime z) return z.toInstant();
        if (value instanceof Instant i) return i;
        if (value instanceof LocalDateTime l) return l.atZone(TimeConfig.BISHKEK).toInstant();
        throw new IllegalArgumentException("Неизвестный тип времени: " + value.getClass());
    }

    /** Время по Бишкеку для показа пользователю (6.7.1). */
    static LocalDateTime local(Object value) {
        Instant i = instant(value);
        return i == null ? null : LocalDateTime.ofInstant(i, TimeConfig.BISHKEK);
    }

    /** Заменить в строках выборки значения времени на LocalDateTime по Бишкеку. */
    static List<Map<String, Object>> localize(List<Map<String, Object>> rows, String... columns) {
        for (Map<String, Object> row : rows)
            for (String c : columns) row.put(c, local(row.get(c)));
        return rows;
    }
}
