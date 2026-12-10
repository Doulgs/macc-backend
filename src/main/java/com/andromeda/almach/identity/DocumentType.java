package com.andromeda.almach.identity;

import com.andromeda.almach.shared.ApiError;
import java.util.Locale;
import java.util.Set;

public enum DocumentType {
    CPF, CNPJ, PASSPORT, RG, NATIONAL_ID, TAX_ID, DRIVER_LICENSE, OTHER;

    private static final Set<String> COUNTRIES = Set.of(Locale.getISOCountries());

    static String country(String value) {
        if (value == null || value.isBlank()) return null;
        String code = value.strip().toUpperCase(Locale.ROOT);
        if (!COUNTRIES.contains(code)) throw ApiError.bad("País inválido.");
        return code;
    }

    String normalize(String value) {
        String document = value == null ? "" : value.strip().toUpperCase(Locale.ROOT);
        if (this != CPF && this != CNPJ) {
            if (document.isEmpty()) throw ApiError.bad("Documento obrigatório.");
            return document;
        }
        String digits = document.replaceAll("[./\\s-]", "");
        boolean valid = this == CPF
                ? digits.matches("[0-9]{11}") && verifies(digits, 9, 10, false) && verifies(digits, 10, 11, false)
                : digits.matches("[A-Z0-9]{12}[0-9]{2}") && verifies(digits, 12, 5, true) && verifies(digits, 13, 6, true);
        if (!valid || digits.chars().distinct().count() == 1) throw ApiError.bad(name() + " inválido.");
        return digits;
    }

    private static boolean verifies(String digits, int length, int weight, boolean cycle) {
        int sum = 0;
        for (int index = 0; index < length; index++) {
            sum += (digits.charAt(index) - '0') * weight--;
            if (cycle && weight == 1) weight = 9;
        }
        int remainder = sum % 11;
        return digits.charAt(length) - '0' == (remainder < 2 ? 0 : 11 - remainder);
    }
}
