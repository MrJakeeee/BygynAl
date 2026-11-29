package com.example.bygynal.admin;

import org.springframework.stereotype.Component;
import java.util.Map;

/** Названия действий администратора для журнала (4.15.7). В шаблонах: {@code @auditActions.title(code)}. */
@Component("auditActions")
public class AuditActions {
    private static final Map<String, String> TITLES = Map.ofEntries(
        Map.entry("CREATE_ESTABLISHMENT", "Создано заведение"),
        Map.entry("UPDATE_ESTABLISHMENT", "Изменено заведение"),
        Map.entry("BLOCK_ESTABLISHMENT", "Заблокировано заведение"),
        Map.entry("UNBLOCK_ESTABLISHMENT", "Разблокировано заведение"),
        Map.entry("CREATE_SELLER", "Создан сотрудник заведения"),
        Map.entry("BLOCK_USER", "Заблокирован пользователь"),
        Map.entry("UNBLOCK_USER", "Разблокирован пользователь"),
        Map.entry("WITHDRAW_OFFER", "Снято предложение"),
        Map.entry("CANCEL_OFFER", "Отменено предложение с заказами"),
        Map.entry("MANUAL_REFUND", "Ручной возврат денег"),
        Map.entry("MARK_REFUNDED", "Возврат отмечен выполненным"),
        Map.entry("CREATE_CATEGORY", "Добавлена категория"),
        Map.entry("UPDATE_CATEGORY", "Изменена категория"),
        Map.entry("HIDE_CATEGORY", "Скрыта категория"),
        Map.entry("SHOW_CATEGORY", "Категория снова доступна"),
        Map.entry("DELETE_CATEGORY", "Удалена категория"));

    public String title(Object code) {
        return code == null ? "" : TITLES.getOrDefault(code.toString(), code.toString());
    }
}
