package com.andromeda.almach;

import com.andromeda.almach.FakeModels.Use;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AssistantIntegrationTest extends ApiTestSupport {
    private static final FakeModels MODELS = new FakeModels();

    @DynamicPropertySource
    static void assistant(DynamicPropertyRegistry registry) {
        for (String provider : new String[]{"anthropic", "openai", "gemini", "deepseek"}) {
            registry.add("almach.assistant.keys." + provider, () -> FakeModels.KEY);
            registry.add("almach.assistant.urls." + provider, MODELS::url);
        }
        registry.add("almach.secrets-key", () -> "bG9jYWwtZGVidWctb25seS1rZXktMDAwMDAwMDAwMDE=");
    }

    @BeforeEach
    void reset() {
        MODELS.requests.clear();
        MODELS.keys.clear();
        MODELS.status = 200;
        MODELS.script = request -> "Oi";
    }

    private JsonNode ask(Actor person, String conversation, String text) {
        var body = conversation == null ? Map.of("text", text) : Map.of("text", text, "conversationId", conversation);
        var started = person.post("/assistant/messages", body, UUID.randomUUID().toString()).expect(202).body();
        return settled(person, started.get("conversation").get("id").asString());
    }

    private JsonNode settled(Actor person, String conversation) {
        for (int attempt = 0; attempt < 150; attempt++) {
            var items = person.get("/assistant/conversations/" + conversation + "/messages").expect(200).body().get("items");
            var last = items.get(items.size() - 1);
            if (!last.get("status").asString().equals("RUNNING")) return last;
            pause();
        }
        throw new AssertionError("The answer did not finish");
    }

    private static void pause() {
        try {
            Thread.sleep(40);
        } catch (InterruptedException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static boolean answered(JsonNode request) {
        return request.toString().contains("tool_result") || request.toString().contains("function_call_output") || request.toString().contains("\"role\":\"tool\"");
    }

    private Actor member(Actor owner, String role) {
        String email = UUID.randomUUID() + "@example.test";
        String url = owner.post("/invitations", Map.of("email", email, "workspaceId", owner.workspace, "role", role)).expect(201).text("inviteUrl");
        var session = call("POST", "/invitations/accept", Map.of("accountSlug", owner.slug, "token", url.substring(url.lastIndexOf('/') + 1, url.indexOf('?')),
                "fullName", "Member", "password", PASSWORD, "termsVersion", TERMS), fromAddress(randomAddress())).expect(200);
        return actor(session.body(), email);
    }

    @Test
    void shouldConsultTheSystemWithTheAccessOfThePersonAndChargeCredits() {
        var owner = register();
        owner.post("/customers", Map.of("name", "Helena Prado")).expect(201);
        MODELS.script = request -> answered(request) ? "Você tem a Helena." : new Use("listar_clientes", Map.of("q", "Helena"));

        var answer = ask(owner, null, "Quem é Helena?");

        assertThat(answer.get("body").asString()).isEqualTo("Você tem a Helena.");
        assertThat(answer.get("steps").get(0).get("status").asString()).isEqualTo("DONE");
        assertThat(MODELS.last().toString()).contains("Helena Prado", "\"signature\":\"signed\"").doesNotContain("tenantOwner");
        // (1000 * 4 + 10000 * 0.2 + 100 * 20) / 1M dollars = 0.008, for each of the two calls.
        assertThat(answer.get("credits").asInt()).isEqualTo(16);
        assertThat(owner.get("/assistant").body().get("credits").get("balance").asInt()).isEqualTo(2000 - 16);
        var entries = owner.get("/assistant/usage").expect(200).body().get("items");
        int sum = 0;
        for (var entry : entries) sum += entry.get("credits").asInt();
        assertThat(entries.size()).isEqualTo(3);
        assertThat(sum).isEqualTo(1984);
    }

    @Test
    void shouldWaitForApprovalAndRunTheActionOnlyOnce() {
        var owner = register();
        String account = owner.financialAccount("100.00");
        MODELS.script = request -> answered(request) ? "Pronto." : new Use("criar_lancamento", Map.of("financialAccountId", account, "type", "EXPENSE",
                "description", "Farinha", "amount", "30.00", "effectiveDate", TODAY.toString(), "status", "CONFIRMED"));

        var waiting = ask(owner, null, "Lance 30 reais de farinha");
        assertThat(waiting.get("status").asString()).isEqualTo("WAITING");
        assertThat(waiting.get("pending").toString()).contains("Farinha", "R$ 30,00", "Bank", "Despesa").doesNotContain(account);
        assertThat(owner.balance(account)).isEqualTo("100.0000");

        String id = waiting.get("id").asString();
        owner.post("/assistant/messages/" + id + "/decision", Map.of("approved", true)).expect(200);
        owner.post("/assistant/messages/" + id + "/decision", Map.of("approved", true)).expect(409);
        var done = settled(owner, waiting.get("conversationId").asString());

        assertThat(done.get("body").asString()).isEqualTo("Pronto.");
        assertThat(owner.balance(account)).startsWith("70.00");
        assertThat(owner.get("/transactions?q=Farinha").body().get("totalItems").asInt()).isEqualTo(1);
    }

    @Test
    void shouldNotActWhenThePersonRefusesOrAsksSomethingElse() {
        var owner = register();
        String account = owner.financialAccount("100.00");
        MODELS.script = request -> answered(request) ? "Tudo bem." : new Use("transferir", Map.of("sourceAccountId", account, "destinationAccountId", account,
                "amount", "10.00", "effectiveDate", TODAY.toString(), "description", "x"));
        var waiting = ask(owner, null, "Transfira");
        owner.post("/assistant/messages/" + waiting.get("id").asString() + "/decision", Map.of("approved", false)).expect(200);
        var done = settled(owner, waiting.get("conversationId").asString());
        assertThat(done.get("steps").get(0).get("status").asString()).isEqualTo("REFUSED");
        assertThat(MODELS.last().toString()).contains("recusou");

        var again = ask(owner, waiting.get("conversationId").asString(), "Transfira de novo");
        assertThat(again.get("status").asString()).isEqualTo("WAITING");
        MODELS.script = request -> "Certo.";
        ask(owner, waiting.get("conversationId").asString(), "Deixa pra lá");
        owner.post("/assistant/messages/" + again.get("id").asString() + "/decision", Map.of("approved", true)).expect(409);
        assertThat(owner.balance(account)).startsWith("100.00");
    }

    @Test
    void shouldOfferOnlyTheAbilitiesOfTheRoleEvenIfTheModelInsists() {
        var owner = register();
        var viewer = member(owner, "VIEWER");
        MODELS.script = request -> answered(request) ? "Sem acesso." : new Use("criar_cliente", Map.of("name", "Invasor"));

        ask(viewer, null, "Cadastre um cliente");

        Set<String> offered = new HashSet<>();
        for (var tool : MODELS.last().get("tools")) offered.add(tool.get("name").asString());
        assertThat(offered).contains("listar_clientes", "painel_financeiro").doesNotContain("criar_cliente", "transferir", "convidar_pessoa", "editar_empresa");
        assertThat(owner.get("/customers?q=Invasor").body().get("totalItems").asInt()).isZero();
        ask(owner, null, "Oi");
        assertThat(MODELS.last().get("tools").size()).isGreaterThan(90);
        viewer.get("/assistant/usage").expect(403);
        viewer.get("/assistant/settings").expect(403);
    }

    @Test
    void shouldKeepConversationsPrivateToEachPerson() throws Exception {
        var owner = register();
        var colleague = member(owner, "ADMIN");
        String conversation = ask(owner, null, "Segredo").get("conversationId").asString();

        colleague.get("/assistant/conversations/" + conversation + "/messages").expect(404);
        colleague.post("/assistant/messages", Map.of("text", "Oi", "conversationId", conversation)).expect(404);
        assertThat(colleague.get("/assistant/conversations").body().get("totalItems").asInt()).isZero();
        try (var connection = runtime(); var statement = connection.createStatement(); var rows = statement.executeQuery("select count(*) from assistant_messages")) {
            rows.next();
            assertThat(rows.getInt(1)).isZero();
        }
        owner.send("DELETE", "/assistant/conversations/" + conversation, null, null, owner.workspace).expect(204);
        owner.get("/assistant/conversations/" + conversation + "/messages").expect(404);
        assertThat(owner.get("/assistant/usage").body().get("totalItems").asInt()).isEqualTo(2);
    }

    @Test
    void shouldAnswerARepeatedQuestionOnce() {
        var owner = register();
        var first = owner.post("/assistant/messages", Map.of("text", "Oi"), "same-key").expect(202).body();
        settled(owner, first.get("conversation").get("id").asString());
        var second = owner.post("/assistant/messages", Map.of("text", "Oi"), "same-key").expect(202).body();
        assertThat(second.get("messages").get(1).get("id")).isEqualTo(first.get("messages").get(1).get("id"));
        assertThat(MODELS.requests).hasSize(1);
    }

    @Test
    void shouldSendOnlyTheLastTwentyInteractions() {
        var owner = register();
        String conversation = null;
        for (int index = 1; index <= 23; index++) conversation = ask(owner, conversation, "Pergunta numero " + index + ".").get("conversationId").asString();
        String request = MODELS.last().get("messages").toString();
        assertThat(request).contains("Pergunta numero 23.", "Pergunta numero 3.").doesNotContain("Pergunta numero 2.");
        assertThat(request.split("Contexto: hoje")).hasSize(2);
    }

    @Test
    void shouldSpeakTheDialectOfEachProvider() {
        var owner = register();
        for (var choice : Map.of("OPENAI", "gpt-6.2-sol", "GEMINI", "gemini-4-hydrogen", "DEEPSEEK", "deepseek-v4-pro").entrySet()) {
            owner.send("PUT", "/assistant/settings", Map.of("provider", choice.getKey(), "model", choice.getValue(), "ownKey", false, "instructions", "Seja breve."), null, owner.workspace).expect(200);
            MODELS.script = request -> answered(request) ? "Feito por " + choice.getKey() : new Use("listar_vendas", Map.of());
            var answer = ask(owner, null, "Vendas?");
            assertThat(answer.get("body").asString()).isEqualTo("Feito por " + choice.getKey());
            assertThat(MODELS.last().get("model").asString()).isEqualTo(choice.getValue());
            assertThat(MODELS.last().toString()).contains("Seja breve.").containsAnyOf("sealed", "thought_signature");
        }
    }

    @Test
    void shouldUseTheKeyOfTheCompanyWithoutEverShowingIt() throws Exception {
        var owner = register();
        owner.send("PUT", "/assistant/providers/OPENAI", Map.of("apiKey", "wrong-key"), null, owner.workspace).expect(422);
        var view = owner.send("PUT", "/assistant/providers/OPENAI", Map.of("apiKey", "company-key-9876"), null, owner.workspace).expect(200);
        assertThat(view.body().toString()).contains("9876").doesNotContain("company-key");
        try (var connection = superuser(); var statement = connection.createStatement(); var rows = statement.executeQuery("select api_key from assistant_credentials")) {
            while (rows.next()) assertThat(rows.getString(1)).doesNotContain("company-key");
        }
        assertThat(owner.get("/assistant/providers/OPENAI/models").expect(200).body().get(0).get("id").asString()).isEqualTo("gpt-fake");
        owner.send("PUT", "/assistant/settings", Map.of("provider", "OPENAI", "model", "gpt-fake", "ownKey", true), null, owner.workspace).expect(200);

        assertThat(ask(owner, null, "Oi").get("credits").asInt()).isEqualTo(2);

        assertThat(MODELS.keys.getLast()).isEqualTo("company-key-9876");
        owner.send("DELETE", "/assistant/providers/OPENAI", null, null, owner.workspace).expect(204);
        assertThat(owner.get("/assistant/settings").body().get("provider").asString()).isEqualTo("ANTHROPIC");
    }

    @Test
    void shouldStopWithoutCreditsAndRenewThemEachMonth() throws Exception {
        var owner = register();
        owner.get("/assistant").expect(200);
        change(owner, "balance=3");
        var answer = ask(owner, null, "Oi");
        assertThat(answer.get("status").asString()).isEqualTo("DONE");
        assertThat(owner.get("/assistant").body().get("credits").get("balance").asInt()).isZero();
        owner.post("/assistant/messages", Map.of("text", "Mais uma")).expect(422);

        change(owner, "period_start=period_start-interval '1 month'");
        assertThat(owner.get("/assistant").body().get("credits").get("balance").asInt()).isEqualTo(2000);
        owner.post("/assistant/messages", Map.of("text", "Agora sim")).expect(202);
    }

    @Test
    void shouldExplainWhenTheProviderFails() {
        var owner = register();
        MODELS.status = 401;
        var answer = ask(owner, null, "Oi");
        assertThat(answer.get("status").asString()).isEqualTo("FAILED");
        assertThat(answer.get("body").asString()).contains("recusou a chave");
        assertThat(owner.get("/assistant").body().get("credits").get("balance").asInt()).isEqualTo(2000);
        MODELS.status = 200;
        assertThat(ask(owner, answer.get("conversationId").asString(), "De novo").get("status").asString()).isEqualTo("DONE");
    }

    @Test
    void shouldReachEveryListThroughTheContract() {
        var owner = register();
        var failures = new HashSet<String>();
        MODELS.script = request -> "Oi";
        ask(owner, null, "Oi");
        for (var tool : MODELS.last().get("tools")) {
            String name = tool.get("name").asString();
            if (!name.matches("(listar|atendentes|contas_do_pdv|ver_plano|painel|relatorio).*") || tool.get("input_schema").get("required").toString().contains("\"id\"")) continue;
            var kinds = tool.get("input_schema").get("properties").path("kind").path("enum");
            Map<String, Object> input = kinds.isMissingNode() || !tool.get("input_schema").get("required").toString().contains("kind") ? Map.of() : Map.of("kind", kinds.get(0).asString());
            MODELS.script = request -> answered(request) ? "ok" : new Use(name, input);
            var answer = ask(owner, null, name);
            if (!answer.get("steps").get(0).get("status").asString().equals("DONE")) failures.add(name + " " + MODELS.last().get("messages"));
        }
        assertThat(failures).isEmpty();
    }

    private static void change(Actor owner, String change) throws Exception {
        try (var connection = superuser(); var statement = connection.prepareStatement("update credit_balances set " + change + " where replace(tenant::text,'-','')=lower(?)")) {
            statement.setString(1, owner.account);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }
}
