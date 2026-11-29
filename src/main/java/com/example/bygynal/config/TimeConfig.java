package com.example.bygynal.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.time.Clock;
import java.time.ZoneId;

/**
 * Единые «часы» приложения (ТЗ 6.7.1): всё время считается по Asia/Bishkek.
 * Сервисы получают Clock через конструктор, поэтому в тестах время можно сдвигать.
 */
@Configuration
public class TimeConfig {
    public static final ZoneId BISHKEK = ZoneId.of("Asia/Bishkek");

    @Bean
    Clock clock() {
        return Clock.system(BISHKEK);
    }
}
