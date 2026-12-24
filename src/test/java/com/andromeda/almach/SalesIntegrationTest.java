package com.andromeda.almach;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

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

    private Response counterSale(Actor owner, String total, List<Map<String, String>> payments) {
        var input = new HashMap<>(owner.sale(total, 1));
        input.put("payments", payments);
        String sale = owner.post("/sales", input).expect(201).text("id");
        return owner.post("/sales/" + sale + "/confirm", Map.of("version", 0)).expect(200);
    }

    private static Map<String, String> tender(String method, String amount) {
        return Map.of("method", method, "amount", amount);
    }

    @Test
    void shouldPutTheMoneyReceivedAtTheCounterInTheAccounts() {
        var owner = register();
        String cash = owner.financialAccount("CASH", "10.00");
        String bank = owner.financialAccount("BANK", "0.00");

        var sale = counterSale(owner, "100.00", List.of(tender("CASH", "70.00"), tender("PIX", "50.00")));

        assertThat(owner.balance(cash)).isEqualTo("60.0000");
        assertThat(owner.balance(bank)).isEqualTo("50.0000");
        assertThat(sale.body().get("installments").size()).isEqualTo(2);
        assertThat(owner.get("/receivables?status=OPEN").body().get("totalItems").asLong()).isZero();
        assertThat(owner.get("/receivables?status=PAID").body().get("totalItems").asLong()).isEqualTo(2);
    }

    @Test
    void shouldKeepAsReceivableWhatIsPaidLaterAndIgnoreWhatIsWaived() {
        var owner = register();
        String bank = owner.financialAccount("BANK", "0.00");

        counterSale(owner, "100.00", List.of(tender("CREDIT_CARD", "60.00"), tender("STORE_CREDIT", "30.00"), tender("COURTESY", "10.00")));

        assertThat(new BigDecimal(owner.balance(bank))).isZero();
        var open = owner.get("/receivables?status=OPEN").body();
        assertThat(open.get("totalItems").asLong()).isEqualTo(2);
        for (var receivable : open.get("items")) assertThat(receivable.get("dueDate").asString()).isEqualTo(TODAY.plusDays(30).toString());
    }

    @Test
    void shouldKeepTheReceivableWhenNoAccountCanTakeTheMoney() {
        var owner = register();

        counterSale(owner, "20.00", List.of(tender("CASH", "20.00")));

        assertThat(owner.get("/receivables?status=OPEN").body().get("totalItems").asLong()).isEqualTo(1);
    }

    @Test
    void shouldFollowTheAccountChosenForEachMethod() {
        var owner = register();
        owner.financialAccount("BANK", "0.00");
        String card = owner.financialAccount("WALLET", "0.00");
        var choices = new ArrayList<Map<String, Object>>();
        choices.add(Map.of("method", "CREDIT_CARD", "financialAccountId", card));
        choices.add(Map.of("method", "PIX"));
        owner.send("PUT", "/sale-payment-accounts", Map.of("accounts", choices), null, owner.workspace).expect(200);

        counterSale(owner, "100.00", List.of(tender("CREDIT_CARD", "80.00"), tender("PIX", "20.00")));

        assertThat(owner.balance(card)).isEqualTo("80.0000");
        assertThat(owner.get("/receivables?status=OPEN").body().get("totalItems").asLong()).isEqualTo(1);
        var other = register();
        other.send("PUT", "/sale-payment-accounts", Map.of("accounts", List.of(Map.of("method", "PIX", "financialAccountId", card))),
                null, other.workspace).expect(404);
    }

    @Test
    void shouldGiveTheMoneyBackWhenTheSaleIsCanceled() {
        var owner = register();
        String cash = owner.financialAccount("CASH", "0.00");
        String sale = counterSale(owner, "35.00", List.of(tender("CASH", "50.00"))).text("id");
        assertThat(owner.balance(cash)).isEqualTo("35.0000");

        owner.post("/sales/" + sale + "/cancel", Map.of()).expect(200);

        assertThat(owner.balance(cash)).isEqualTo("0.0000");
        assertThat(owner.get("/receivables?status=CANCELED").body().get("totalItems").asLong()).isEqualTo(1);
        owner.post("/sales/" + sale + "/cancel", Map.of()).expect(409);
    }

    @Test
    void shouldReceiveOnceWhenTheConfirmationIsRepeatedAtTheSameTime() {
        var owner = register();
        String cash = owner.financialAccount("CASH", "0.00");
        var input = new HashMap<>(owner.sale("40.00", 1));
        input.put("payments", List.of(tender("CASH", "40.00")));
        String sale = owner.post("/sales", input).expect(201).text("id");

        var statuses = IntStream.range(0, 6).mapToObj(index -> CompletableFuture.supplyAsync(() ->
                owner.post("/sales/" + sale + "/confirm", Map.of("version", 0)).status())).toList()
                .stream().map(CompletableFuture::join).toList();

        assertThat(statuses).filteredOn(status -> status == 200).hasSize(1);
        assertThat(owner.balance(cash)).isEqualTo("40.0000");
    }
}
