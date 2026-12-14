package com.andromeda.almach.purchasing;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Money;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Purchase and fiscal data of a catalog item, shared by the catalog form and the catalog import.
 * Rates are percentages (0 to 100); codes follow the NF-e layout.
 */
public record CatalogFiscal(String costPrice, String marginPercent, String barcode, String ncm, String cest, String cfop,
                            String origin, String icmsRate, String ipiRate, String pisRate, String cofinsRate,
                            String issRate, UUID supplierId, String supplierCode) {

    /** Column names, in the order of {@link #values(String)}. */
    public static final List<String> COLUMNS = List.of("cost_price", "margin_percent", "barcode", "ncm", "cest", "cfop",
            "origin", "icms_rate", "ipi_rate", "pis_rate", "cofins_rate", "iss_rate", "supplier_id", "supplier_code");

    public static final CatalogFiscal EMPTY = new CatalogFiscal(null, null, null, null, null, null, null, null, null,
            null, null, null, null, null);

    /**
     * Validated values in {@link #COLUMNS} order; blanks become null.
     *
     * @param label prefix of error messages, such as "Item 3: ", or empty
     */
    public List<Object> values(String label) {
        List<Object> values = new ArrayList<>();
        values.add(blank(costPrice) ? null : money(costPrice, label + "Custo inválido."));
        values.add(blank(marginPercent) ? null : margin(marginPercent, label));
        values.add(code(barcode, "[0-9]{8,14}", label + "Código de barras (GTIN) deve ter de 8 a 14 dígitos."));
        values.add(code(ncm, "[0-9]{8}", label + "NCM deve ter 8 dígitos."));
        values.add(code(cest, "[0-9]{7}", label + "CEST deve ter 7 dígitos."));
        values.add(code(cfop, "[1-7][0-9]{3}", label + "CFOP deve ter 4 dígitos."));
        if (!blank(origin) && !origin.strip().matches("[0-8]")) throw ApiError.invalid(label + "Origem deve estar entre 0 e 8.");
        values.add(blank(origin) ? null : Short.valueOf(origin.strip()));
        for (String rate : new String[]{icmsRate, ipiRate, pisRate, cofinsRate, issRate}) values.add(rate(rate, label));
        values.add(supplierId);
        String code = blank(supplierCode) ? null : supplierCode.strip();
        if (code != null && code.length() > 60) throw ApiError.invalid(label + "Código do fornecedor muito longo.");
        values.add(code);
        return values;
    }

    static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static BigDecimal money(String value, String message) {
        try {
            return Money.unit(value.strip());
        } catch (ApiError error) {
            throw ApiError.invalid(message);
        }
    }

    private static BigDecimal margin(String value, String label) {
        var number = decimal(value, label + "Margem inválida.");
        if (number.compareTo(BigDecimal.valueOf(-100)) < 0 || number.compareTo(BigDecimal.valueOf(10_000)) > 0) {
            throw ApiError.invalid(label + "Margem deve estar entre -100% e 10000%.");
        }
        return number;
    }

    private static BigDecimal rate(String value, String label) {
        if (blank(value)) return null;
        var number = decimal(value, label + "Alíquota inválida.");
        if (number.signum() < 0 || number.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw ApiError.invalid(label + "Alíquotas devem estar entre 0% e 100%.");
        }
        return number;
    }

    private static BigDecimal decimal(String value, String message) {
        if (!value.strip().matches("-?[0-9]{1,5}(\\.[0-9]{1,4})?")) throw ApiError.invalid(message);
        return new BigDecimal(value.strip());
    }

    private static String code(String value, String pattern, String message) {
        if (blank(value)) return null;
        String digits = value.strip().replaceAll("[.\\-\\s]", "");
        if (!digits.matches(pattern)) throw ApiError.invalid(message);
        return digits;
    }
}
