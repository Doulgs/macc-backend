package com.andromeda.almach;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TenantIsolationIntegrationTest extends ApiTestSupport {
    @Test
    void shouldHideRecordsFromAnotherAccount() {
        var first = register();
        var second = register();
        String account = first.financialAccount("100.00");

        second.get("/financial-accounts/" + account).expect(404);
        second.patch("/financial-accounts/" + account, Map.of("name", "Stolen")).expect(404);
        assertThat(second.get("/financial-accounts").expect(200).body().get("totalItems").asLong()).isZero();
        assertThat(first.balance(account)).isEqualTo("100.0000");
    }

    @Test
    void shouldRejectTheWorkspaceOfAnotherAccount() {
        var first = register();
        var second = register();

        second.send("GET", "/financial-accounts", null, null, first.workspace).expect(403);
    }

    @Test
    void shouldRejectReferencesToRecordsOfAnotherAccount() {
        var first = register();
        var second = register();
        String foreign = first.financialAccount("0.00");

        second.post("/transactions", Map.of("financialAccountId", foreign, "type", "INCOME", "description", "Income",
                "amount", "10.00", "effectiveDate", TODAY.toString(), "status", "CONFIRMED")).expect(404);
    }

    @Test
    void shouldReturnNothingWithoutTenantContextInTheDatabase() throws Exception {
        register().financialAccount("10.00");
        try (var connection = runtime(); var statement = connection.createStatement();
             var result = statement.executeQuery("select count(*) from financial_accounts")) {
            result.next();
            assertThat(result.getLong(1)).isZero();
        }
    }

    @Test
    void shouldRequireAuthentication() {
        call("GET", "/financial-accounts", null, Map.of()).expect(401);
    }
}
