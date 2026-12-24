package com.andromeda.almach;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SalesIntegrationTest extends ApiTestSupport {
    private static final String ALPHANUMERIC_CNPJ = "12.ABC.345/01DE-35";

    @Test
    void shouldCreateOneSaleWhenTheRequestIsRetried() {
        var owner = register();
        var input = owner.sale("50.00", 1);

        String first = owner.post("/sales", input, "counter-sale").expect(201).text("id");
        String second = owner.post("/sales", input, "counter-sale").expect(201).text("id");

        assertThat(second).isEqualTo(first);
        assertThat(owner.get("/sales").body().get("totalItems").asLong()).isEqualTo(1);
        owner.post("/sales", owner.sale("60.00", 1), "counter-sale").expect(409);
    }

    @Test
    void shouldSplitTheTotalIntoInstallmentsWithoutLosingCents() {
        var owner = register();
        String sale = owner.post("/sales", owner.sale("100.00", 3)).expect(201).text("id");

        var installments = owner.post("/sales/" + sale + "/confirm", Map.of("version", 0)).expect(200).body().get("installments");

        assertThat(installments.size()).isEqualTo(3);
        BigDecimal total = BigDecimal.ZERO;
        for (var installment : installments) total = total.add(new BigDecimal(installment.get("amount").asString()));
        assertThat(total).isEqualByComparingTo("100.00");
    }

    @Test
    void shouldAcceptAlphanumericCnpj() {
        var owner = register();

        var customer = owner.post("/customers", Map.of("name", "Customer", "documentType", "CNPJ",
                "documentNumber", ALPHANUMERIC_CNPJ)).expect(201);
        var supplier = owner.post("/suppliers", Map.of("name", "Supplier", "documentNumber", ALPHANUMERIC_CNPJ)).expect(201);

        assertThat(customer.text("documentNumber")).isEqualTo("12ABC34501DE35");
        assertThat(supplier.text("documentNumber")).isEqualTo("12ABC34501DE35");
        assertThat(supplier.text("documentType")).isEqualTo("CNPJ");
        owner.post("/suppliers", Map.of("name", "Invalid", "documentNumber", "ABCDEFGHIJK")).expect(422);
    }

    @Test
    void shouldReceiveStockFromAnInvoiceWithAlphanumericKeyOnlyOnce() {
        var owner = register();
        Map<String, Object> request = Map.of("invoiceKey", "352612" + "12ABC34501DE" + "35" + "55001000000001100000001" + "7",
                "items", List.of(Map.of("name", "Product", "kind", "PRODUCT", "unit", "UN", "basePrice", "10.00",
                        "sku", "SKU-1", "costPrice", "5.00", "invoiceLine", 1, "receivedQuantity", "3")));

        String product = owner.post("/catalog-items/import", request).expect(200).body().get("items").get(0).get("id").asString();

        assertThat(owner.get("/catalog-items/" + product + "/stock").text("balance")).isEqualTo("3.0000");
        owner.post("/catalog-items/import", request).expect(409);
    }
}
