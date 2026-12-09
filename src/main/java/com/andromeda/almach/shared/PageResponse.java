package com.andromeda.almach.shared;

import java.util.List;

public record PageResponse<T>(List<T> items, int page, int size, long totalItems, long totalPages) {
    public static <T> PageResponse<T> of(List<T> items, int page, int size, long count) {
        return new PageResponse<>(items, page, size, count, (count + size - 1) / size);
    }

    public static long offset(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw ApiError.bad("Página deve ser não negativa e tamanho deve estar entre 1 e 100.");
        }
        return (long) page * size;
    }
}
