package com.example.bygynal.web;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Страница ошибки рисуется настоящим сервером: MockMvc не выполняет переход на /error.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ErrorPageTests {
    @LocalServerPort int port;

    record Response(int status, String body) {}

    private Response get(String path, String accept) throws IOException {
        var c = (HttpURLConnection) URI.create("http://localhost:" + port + path).toURL().openConnection();
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("Accept", accept);
        int status = c.getResponseCode();
        try (InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream()) {
            return new Response(status, in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test void missingPageShowsSiteErrorPage() throws IOException {
        var res = get("/offers/00000000-0000-0000-0000-000000000000", "text/html");
        assertEquals(404, res.status());
        assertTrue(res.body().contains("Страница не найдена"), res.body());
        assertTrue(res.body().contains("Перейти в каталог"));
        assertFalse(res.body().contains("Whitelabel"));
    }

    @Test void apiErrorsStayJson() throws IOException {
        var res = get("/api/orders", "application/json");
        assertEquals(401, res.status());
        assertTrue(res.body().contains("\"message\""), res.body());
    }
}
