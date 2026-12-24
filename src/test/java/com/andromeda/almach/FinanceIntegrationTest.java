package com.andromeda.almach;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

class FinanceIntegrationTest extends ApiTestSupport {
    @Test
    void shouldKeepTheTotalWhenTransferring() {
        var owner = register();
        String source = owner.financialAccount("100.00");
        String destination = owner.financialAccount("0.00");

        owner.post("/transfers", Map.of("sourceAccountId", source, "destinationAccountId", destination,
                "amount", "25.10", "effectiveDate", TODAY.toString(), "description", "Transfer"), "transfer").expect(201);

        assertThat(owner.balance(source)).isEqualTo("74.9000");
        assertThat(owner.balance(destination)).isEqualTo("25.1000");
    }

    @Test
    void shouldPostOnceForTheSameIdempotencyKey() {
        var owner = register();
        String account = owner.financialAccount("0.00");
        Map<String, Object> entry = Map.of("financialAccountId", account, "type", "EXPENSE", "description", "Expense",
                "amount", "30.00", "effectiveDate", TODAY.toString(), "status", "CONFIRMED");

        String first = owner.post("/transactions", entry, "same-key").text("id");
        String second = owner.post("/transactions", entry, "same-key").text("id");

        assertThat(second).isEqualTo(first);
        assertThat(owner.balance(account)).isEqualTo("-30.0000");
    }

    @Test
    void shouldAcceptOnlyOneOfTwoConcurrentPaymentsAboveTheBalance() throws Exception {
        var owner = register();
        String account = owner.financialAccount("0.00");
        String receivable = owner.post("/receivables", Map.of("description", "Receivable", "amount", "100.00",
                "dueDate", TODAY.toString())).expect(201).text("id");
        var start = new CountDownLatch(1);
        Callable<Integer> payment = () -> {
            start.await();
            return owner.post("/receivables/" + receivable + "/payments",
                    Map.of("financialAccountId", account, "amount", "80.00"), UUID.randomUUID().toString()).status();
        };

        List<Integer> statuses;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(payment);
            var two = pool.submit(payment);
            start.countDown();
            statuses = List.of(one.get(), two.get());
        }

        assertThat(statuses).filteredOn(status -> status < 300).hasSize(1);
        assertThat(statuses).contains(422);
        assertThat(owner.balance(account)).isEqualTo("80.0000");
    }

    @Test
    void shouldRestoreTheBalanceAndTheDebtWhenReversingAPayment() {
        var owner = register();
        String account = owner.financialAccount("0.00");
        String receivable = owner.post("/receivables", Map.of("description", "Receivable", "amount", "200.00",
                "dueDate", TODAY.toString())).expect(201).text("id");
        String path = "/receivables/" + receivable;
        owner.post(path + "/payments", Map.of("financialAccountId", account, "amount", "75.00"), "first").expect(201);
        String payment = owner.post(path + "/payments", Map.of("financialAccountId", account, "amount", "125.00"), "second").expect(201).text("id");
        assertThat(owner.get(path).text("status")).isEqualTo("PAID");

        owner.post("/payments/" + payment + "/reverse", Map.of(), "reverse").expect(200);

        assertThat(owner.get(path).text("status")).isEqualTo("PARTIAL");
        assertThat(owner.get(path).text("outstandingAmount")).isEqualTo("125.0000");
        assertThat(owner.balance(account)).isEqualTo("75.0000");
    }
}
