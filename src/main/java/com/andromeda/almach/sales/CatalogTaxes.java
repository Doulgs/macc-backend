package com.andromeda.almach.sales;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Money;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Tax details and sale discount of a catalog item, edited by the item form only.
 * CST codes follow the NF-e layout; rates are percentages (0 to 100) and the ST markup (MVA) goes up to 1000.
 */
record CatalogTaxes(String discountPercent, String discountAmount, String icmsCst, String icmsBaseReduction,
                    String ipiCst, String ipiFrameworkCode, String pisCst, String cofinsCst, String icmsSt,
                    String icmsStMarkup, String icmsStRate, String fcpStRate, String taxClassCode, String cbsRate,
                    String ibsRate) {

    /** Column names, in the order of {@link #values()}. */
    static final List<String> COLUMNS = List.of("discount_percent", "discount_amount", "icms_cst",
            "icms_base_reduction", "ipi_cst", "ipi_framework_code", "pis_cst", "cofins_cst", "icms_st",
            "icms_st_markup", "icms_st_rate", "fcp_st_rate", "tax_class_code", "cbs_rate", "ibs_rate");

    /** Validated values in {@link #COLUMNS} order; blanks become null, except ICMS ST, which is off. */
    List<Object> values() {
        List<Object> values = new ArrayList<>();
        values.add(percent(discountPercent, 100, "Desconto deve estar entre 0% e 100%."));
        values.add(money(discountAmount, "Valor do desconto inválido."));
        values.add(code(icmsCst, "[0-9]{2}", "CST do ICMS deve ter 2 dígitos."));
        values.add(percent(icmsBaseReduction, 100, "Redução da base deve estar entre 0% e 100%."));
        values.add(code(ipiCst, "[0-9]{2}", "CST do IPI deve ter 2 dígitos."));
        values.add(code(ipiFrameworkCode, "[0-9]{3}", "Enquadramento do IPI deve ter 3 dígitos."));
        values.add(code(pisCst, "[0-9]{2}", "CST do PIS deve ter 2 dígitos."));
        values.add(code(cofinsCst, "[0-9]{2}", "CST da COFINS deve ter 2 dígitos."));
        values.add(Boolean.parseBoolean(blank(icmsSt) ? "false" : icmsSt.strip()));
        values.add(percent(icmsStMarkup, 1000, "MVA deve estar entre 0% e 1000%."));
        values.add(percent(icmsStRate, 100, "Alíquota ST deve estar entre 0% e 100%."));
        values.add(percent(fcpStRate, 100, "FCP ST deve estar entre 0% e 100%."));
        values.add(code(taxClassCode, "[0-9]{6}", "cClassTrib deve ter 6 dígitos."));
        values.add(percent(cbsRate, 100, "Alíquota CBS deve estar entre 0% e 100%."));
        values.add(percent(ibsRate, 100, "Alíquota IBS deve estar entre 0% e 100%."));
        return values;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static BigDecimal percent(String value, int max, String message) {
        if (blank(value)) return null;
        if (!value.strip().matches("[0-9]{1,4}(\\.[0-9]{1,4})?")) throw ApiError.invalid(message);
        var number = new BigDecimal(value.strip());
        if (number.compareTo(BigDecimal.valueOf(max)) > 0) throw ApiError.invalid(message);
        return number;
    }

    private static BigDecimal money(String value, String message) {
        if (blank(value)) return null;
        try {
            var amount = Money.unit(value.strip());
            if (amount.signum() < 0) throw ApiError.invalid(message);
            return amount;
        } catch (ApiError error) {
            throw ApiError.invalid(message);
        }
    }

    private static String code(String value, String pattern, String message) {
        if (blank(value)) return null;
        String digits = value.strip().replaceAll("[.\\-\\s]", "");
        if (!digits.matches(pattern)) throw ApiError.invalid(message);
        return digits;
    }
}
