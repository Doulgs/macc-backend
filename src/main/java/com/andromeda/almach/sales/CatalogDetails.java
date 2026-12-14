package com.andromeda.almach.sales;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * Registration details of a catalog item edited by the item form only: identification, weight and volume,
 * references and purchase costs. Weights are in kilograms; percentages range from 0 to 100.
 */
record CatalogDetails(String complement, String packaging, String grossWeight, String netWeight, String volumeFactor,
                      String originalCode, String manufacturerCode, String commissionPercent, String freightAmount,
                      String supplierPrice, String supplierPriceDate, String costPriceDate, String costFactor,
                      String costFactorDate) {

    /** Column names, in the order of {@link #values()}. */
    static final List<String> COLUMNS = List.of("complement", "packaging", "gross_weight", "net_weight",
            "volume_factor", "original_code", "manufacturer_code", "commission_percent", "freight_amount",
            "supplier_price", "supplier_price_date", "cost_price_date", "cost_factor", "cost_factor_date");

    /** Validated values in {@link #COLUMNS} order; blanks become null. */
    List<Object> values() {
        List<Object> values = new ArrayList<>();
        values.add(text(complement, 160, "Complemento muito longo."));
        values.add(text(packaging, 40, "Espécie muito longa."));
        values.add(weight(grossWeight, "Peso bruto inválido."));
        values.add(weight(netWeight, "Peso líquido inválido."));
        values.add(factor(volumeFactor, "Fator de volume deve ser maior que zero."));
        values.add(text(originalCode, 60, "Número original muito longo."));
        values.add(text(manufacturerCode, 60, "Número do fabricante muito longo."));
        values.add(percent(commissionPercent));
        values.add(money(freightAmount, "Frete inválido."));
        values.add(money(supplierPrice, "Preço do fornecedor inválido."));
        values.add(date(supplierPriceDate, "Data do preço do fornecedor inválida."));
        values.add(date(costPriceDate, "Data do último custo inválida."));
        values.add(factor(costFactor, "Fator de custo deve ser maior que zero."));
        values.add(date(costFactorDate, "Data do fator inválida."));
        return values;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String text(String value, int max, String message) {
        if (blank(value)) return null;
        String text = value.strip();
        if (text.length() > max) throw ApiError.invalid(message);
        return text;
    }

    private static BigDecimal money(String value, String message) {
        if (blank(value)) return null;
        try {
            return Money.unit(value.strip());
        } catch (ApiError error) {
            throw ApiError.invalid(message);
        }
    }

    private static BigDecimal weight(String value, String message) {
        if (blank(value)) return null;
        if (!value.strip().matches("[0-9]{1,11}(\\.[0-9]{1,3})?")) throw ApiError.invalid(message);
        return new BigDecimal(value.strip());
    }

    private static BigDecimal factor(String value, String message) {
        if (blank(value)) return null;
        if (!value.strip().matches("[0-9]{1,8}(\\.[0-9]{1,4})?")) throw ApiError.invalid(message);
        var number = new BigDecimal(value.strip());
        if (number.signum() <= 0) throw ApiError.invalid(message);
        return number;
    }

    private static BigDecimal percent(String value) {
        if (blank(value)) return null;
        String message = "Comissão deve estar entre 0% e 100%.";
        if (!value.strip().matches("[0-9]{1,3}(\\.[0-9]{1,4})?")) throw ApiError.invalid(message);
        var number = new BigDecimal(value.strip());
        if (number.compareTo(BigDecimal.valueOf(100)) > 0) throw ApiError.invalid(message);
        return number;
    }

    private static LocalDate date(String value, String message) {
        if (blank(value)) return null;
        try {
            return LocalDate.parse(value.strip());
        } catch (DateTimeParseException error) {
            throw ApiError.invalid(message);
        }
    }
}
