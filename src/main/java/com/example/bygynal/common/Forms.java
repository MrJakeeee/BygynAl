package com.example.bygynal.common;

/** Проверка текстовых полей форм: обрезка пробелов, обязательность и длина. */
public final class Forms {
    private Forms() {}

    /** Строка без пробелов по краям; пустая строка — {@code null}. */
    public static String trim(String s) {
        if (s == null) return null;
        s = s.trim();
        return s.isEmpty() ? null : s;
    }

    public static String required(String value, int max, String emptyMessage, String longMessage) {
        String s = trim(value);
        if (s == null) throw new ApiError(400, emptyMessage);
        if (s.length() > max) throw new ApiError(400, longMessage);
        return s;
    }

    public static String optional(String value, int max, String longMessage) {
        String s = trim(value);
        if (s != null && s.length() > max) throw new ApiError(400, longMessage);
        return s;
    }
}
