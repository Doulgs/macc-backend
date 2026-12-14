package com.andromeda.almach.shared;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ApiError.class)
    ProblemDetail business(ApiError error, HttpServletRequest request) {
        return problem(error.status(), error.code(), error.getMessage(), request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail validation(MethodArgumentNotValidException error, HttpServletRequest request) {
        Map<String, List<String>> fields = new LinkedHashMap<>();
        error.getBindingResult().getFieldErrors().forEach(field ->
                fields.computeIfAbsent(field.getField(), key -> new ArrayList<>()).add(field.getDefaultMessage()));
        var response = problem(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Revise os campos informados.", request);
        response.setProperty("fieldErrors", fields);
        return response;
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, HttpMessageNotReadableException.class})
    ProblemDetail malformed(Exception error, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Requisição inválida.", request);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ProblemDetail constraint(DataIntegrityViolationException error, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, "CONFLICT", "Os dados conflitam com um registro ou vínculo existente.", request);
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception error, HttpServletRequest request) {
        if (error instanceof org.springframework.web.ErrorResponse response) {
            return response.getBody();
        }
        LOGGER.error("Unexpected request failure ({}) trace={}", error.getClass().getSimpleName(),
                request.getAttribute("traceId"), error);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Falha inesperada.", request);
    }

    private ProblemDetail problem(HttpStatus status, String code, String detail, HttpServletRequest request) {
        var response = ProblemDetail.forStatusAndDetail(status, detail);
        response.setProperty("code", code);
        response.setProperty("traceId", request.getAttribute("traceId"));
        return response;
    }
}
