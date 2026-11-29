package com.example.bygynal.common;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Одна страница списка: элементы, номер страницы (с 1), размер и общее число записей.
 * Номер страницы, выходящий за пределы, приводится к последней существующей странице.
 */
public record PageResult<T>(List<T> items, int page, int size, long total) {
    /** Номер страницы из запроса: всё, что меньше 1 или не число, — первая страница. */
    public static int pageNumber(Integer requested) { return requested == null || requested < 1 ? 1 : requested; }

    /** Страница по запросу «сколько всего» и «дай записи с offset». */
    public static <T> PageResult<T> of(int requested, int size, long total, java.util.function.BiFunction<Integer, Integer, List<T>> fetch) {
        int pages = (int) Math.max(1, (total + size - 1) / size);
        int page = Math.min(pageNumber(requested), pages);
        List<T> items = total == 0 ? List.of() : fetch.apply(size, (page - 1) * size);
        return new PageResult<>(items, page, size, total);
    }

    public int totalPages() { return (int) Math.max(1, (total + size - 1) / size); }
    public boolean hasPrevious() { return page > 1; }
    public boolean hasNext() { return page < totalPages(); }
    public boolean isEmpty() { return items.isEmpty(); }
    /** Номер первой записи на странице (для подписи «Показано 21–40 из 87»). */
    public long from() { return total == 0 ? 0 : (long) (page - 1) * size + 1; }
    public long to() { return Math.min(total, (long) page * size); }

    /** Номера страниц для пагинатора: первая, последняя и соседние с текущей; 0 — пропуск «…». */
    public List<Integer> numbers() {
        int last = totalPages();
        List<Integer> out = new ArrayList<>();
        for (int i = 1; i <= last; i++) {
            if (i == 1 || i == last || Math.abs(i - page) <= 1) out.add(i);
            else if (!out.isEmpty() && out.get(out.size() - 1) != 0) out.add(0);
        }
        return out;
    }

    public <R> PageResult<R> map(Function<T, R> f) { return new PageResult<>(items.stream().map(f).toList(), page, size, total); }
}
