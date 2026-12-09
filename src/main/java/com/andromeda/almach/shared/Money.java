package com.andromeda.almach.shared;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class Money {
    private Money() {
    }

    public static BigDecimal amount(String input, boolean allowZero) {
        BigDecimal value = parse(input, 2, false, 15);
        if (!allowZero && value.signum() == 0) throw ApiError.invalid("O valor deve ser positivo.");
        return value;
    }

    public static BigDecimal signed(String input) {
        return parse(input, 2, true, 15);
    }

    public static BigDecimal unit(String input) {
        return parse(input, 4, false, 15);
    }

    public static BigDecimal quantity(String input) {
        BigDecimal value = parse(input, 4, false, 14);
        if (value.signum() == 0) throw ApiError.invalid("A quantidade deve ser positiva.");
        return value;
    }

    public static BigDecimal round(BigDecimal input) {
        return input.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal parse(String input, int scale, boolean signed, int integerDigits) {
        if (input == null || !input.matches((signed ? "-?" : "") + "[0-9]{1," + integerDigits + "}(\\.[0-9]{1,4})?")) {
            throw ApiError.invalid("Valor decimal inválido.");
        }
        try {
            return new BigDecimal(input).setScale(scale, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException error) {
            throw ApiError.invalid("Casas decimais excedem a precisão permitida.");
        }
    }
}
