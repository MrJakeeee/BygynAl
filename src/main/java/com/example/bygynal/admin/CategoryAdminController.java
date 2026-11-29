package com.example.bygynal.admin;

import com.example.bygynal.category.Categories;
import com.example.bygynal.common.Web;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.util.UUID;

/** Управление категориями наборов (только администратор). Каждое изменение записывается в журнал. */
@RestController
@RequestMapping("/api/admin/categories")
@Transactional
public class CategoryAdminController {
    private final Categories categories;
    private final AuditLog audit;

    public CategoryAdminController(Categories categories, AuditLog audit) { this.categories = categories; this.audit = audit; }

    public record Form(String name, String icon, Integer sortOrder) {}
    public record Active(boolean active) {}

    @GetMapping
    Object list() { return categories.list(false); }

    @PostMapping
    Object create(Authentication a, @RequestBody Form f) {
        UUID id = categories.create(f.name(), f.icon());
        audit.record(a, "CREATE_CATEGORY", id, f.name().trim());
        return Map.of("id", id, "message", "Категория добавлена");
    }

    @PatchMapping("/{id}")
    Object update(Authentication a, @PathVariable UUID id, @RequestBody Form f) {
        categories.update(id, f.name(), f.icon(), f.sortOrder());
        audit.record(a, "UPDATE_CATEGORY", id, f.name().trim());
        return Web.message("Категория сохранена");
    }

    @PostMapping("/{id}/active")
    Object active(Authentication a, @PathVariable UUID id, @RequestBody Active body) {
        categories.setActive(id, body.active());
        audit.record(a, body.active() ? "SHOW_CATEGORY" : "HIDE_CATEGORY", id, null);
        return Web.message(body.active() ? "Категория снова доступна" : "Категория скрыта");
    }

    @DeleteMapping("/{id}")
    Object delete(Authentication a, @PathVariable UUID id) {
        String name = categories.delete(id);
        audit.record(a, "DELETE_CATEGORY", id, name);
        return Web.message("Категория удалена");
    }
}
