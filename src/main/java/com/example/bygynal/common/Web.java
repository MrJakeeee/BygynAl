package com.example.bygynal.common;

import com.example.bygynal.config.SecurityConfig;
import org.springframework.security.core.Authentication;
import java.util.Map;
import java.util.UUID;

/** Общие помощники веб-слоя: текущий пользователь и ответ API с сообщением. */
public final class Web {
    private Web() {}

    /** Идентификатор пользователя текущей сессии. */
    public static UUID userId(Authentication a) {
        return ((SecurityConfig.Principal) a.getPrincipal()).id();
    }

    /** Ответ API вида {"message": "..."}. */
    public static Map<String, String> message(String text) {
        return Map.of("message", text);
    }
}
