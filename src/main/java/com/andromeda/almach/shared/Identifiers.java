package com.andromeda.almach.shared;

import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

public final class Identifiers {
    private static final Pattern COMPACT = Pattern.compile("[0-9A-F]{32}");

    private Identifiers() {}

    public static String format(UUID id) {
        return id.toString().replace("-", "").toUpperCase(Locale.ROOT);
    }

    public static UUID parse(String value) {
        if (value == null || !COMPACT.matcher(value).matches()) {
            throw new IllegalArgumentException("Identificador inválido.");
        }
        return UUID.fromString(value.substring(0, 8) + "-" + value.substring(8, 12)
                + "-" + value.substring(12, 16) + "-" + value.substring(16, 20)
                + "-" + value.substring(20));
    }
}
