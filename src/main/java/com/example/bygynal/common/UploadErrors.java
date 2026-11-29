package com.example.bygynal.common;

import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import java.util.Map;

/** Слишком большой файл отсекается ещё до контроллера, поэтому ошибку переводим здесь. */
@RestControllerAdvice
public class UploadErrors {
    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    org.springframework.http.ResponseEntity<?> tooLarge() {
        return org.springframework.http.ResponseEntity.status(413).body(Map.of("message", "Фото должно быть не больше 5 МБ, всего не больше 16 МБ"));
    }
}
