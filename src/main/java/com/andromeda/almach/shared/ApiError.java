package com.andromeda.almach.shared;

import org.springframework.http.HttpStatus;

public final class ApiError extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public ApiError(HttpStatus status, String code, String detail) {
        super(detail);
        this.status = status;
        this.code = code;
    }

    public static ApiError bad(String detail) {
        return new ApiError(HttpStatus.BAD_REQUEST, "INVALID_INPUT", detail);
    }

    public static ApiError unauthorized() {
        return new ApiError(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Credenciais ou sessão inválidas.");
    }

    public static ApiError forbidden() {
        return new ApiError(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "Você não tem acesso a este recurso.");
    }

    public static ApiError missing() {
        return new ApiError(HttpStatus.NOT_FOUND, "NOT_FOUND", "Recurso não encontrado.");
    }

    public static ApiError conflict(String detail) {
        return new ApiError(HttpStatus.CONFLICT, "CONFLICT", detail);
    }

    public static ApiError invalid(String detail) {
        return new ApiError(HttpStatus.UNPROCESSABLE_CONTENT, "BUSINESS_RULE", detail);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
