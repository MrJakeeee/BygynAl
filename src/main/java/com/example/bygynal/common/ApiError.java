package com.example.bygynal.common;

/** Ошибка бизнес-правила: HTTP-статус и сообщение для пользователя. */
public class ApiError extends RuntimeException {
    public final int status;
    public ApiError(int status, String message) { super(message); this.status=status; }
}
