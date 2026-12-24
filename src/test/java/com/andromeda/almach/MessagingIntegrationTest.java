package com.andromeda.almach;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class MessagingIntegrationTest extends ApiTestSupport {
    private static final String SECRET = "meta-app-secret";
    private static final FakeMeta META = new FakeMeta();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static int numbers = 100_000;
    @Autowired
    private Environment environment;

    @DynamicPropertySource
    static void meta(DynamicPropertyRegistry registry) {
        registry.add("almach.meta.app-id", () -> "app");
        registry.add("almach.meta.app-secret", () -> SECRET);
        registry.add("almach.meta.verify-token", () -> "verify-me");
        registry.add("almach.meta.signup-configuration-id", () -> "configuration");
        registry.add("almach.meta.api-url", META::url);
        registry.add("almach.secrets-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
        registry.add("ALMACH_MESSAGE_EVENTS_INITIAL_DELAY_MS", () -> "0");
        registry.add("ALMACH_MESSAGE_EVENTS_DELAY_MS", () -> "300");
    }

    @AfterEach
    void answerAgain() {
        META.refuseWith = 0;
        META.dropAnswer = false;
        META.beforeAnswer = null;
    }

    private record Line(Actor owner, String channel, String number, String account, String token) {
    }

    private Line connect(Actor owner, String... shared) {
        int next = numbers++;
        String token = "token-with-enough-length-" + next;
        META.tokens.put(token, shared.length == 0 ? new String[]{"9" + next, "8" + next} : new String[]{"9" + next, "8" + next, "shared"});
        var channel = owner.post("/message-channels/whatsapp/token", Map.of("accessToken", token, "accountId", "9" + next, "phoneNumberId", "8" + next)).expect(201);
        assertThat(channel.body().toString()).doesNotContain(token);
        return new Line(owner, channel.text("id"), "8" + next, "9" + next, token);
    }

    private static String message(String id, String from, String user, String text) {
        return """
                "contacts":[{"profile":{"name":"Ana"}%s%s}],"messages":[{%s%s"id":"%s","timestamp":"%d","type":"text","text":{"body":"%s"}}]
                """.formatted(from == null ? "" : ",\"wa_id\":\"" + from + "\"", user == null ? "" : ",\"user_id\":\"" + user + "\"",
                from == null ? "" : "\"from\":\"" + from + "\",", user == null ? "" : "\"from_user_id\":\"" + user + "\",", id, Instant.now().getEpochSecond(), text);
    }

    private int notify(Line line, String content) {
        return notify(line, "messages", content);
    }

    private int notify(Line line, String field, String content) {
        String body = """
                {"object":"whatsapp_business_account","entry":[{"id":"%s","changes":[{"field":"%s","value":{"metadata":{"display_phone_number":"551140000000","phone_number_id":"%s"},%s}}]}]}
                """.formatted(line.account, field, line.number, content);
        return deliver(body, sign(body));
    }

    private int deliver(String body, String signature) {
        try {
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + environment.getProperty("local.server.port") + "/api/v1/messaging/webhook"))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
            if (signature != null) request.header("X-Hub-Signature-256", signature);
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String sign(String body) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static JsonNode only(Actor owner) {
        // The retry worker may take an event just before the request does, and then finishes it a moment later.
        var list = owner.get("/conversations").expect(200).body();
        for (int attempt = 0; attempt < 40 && list.get("totalItems").asLong() == 0; attempt++) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException failure) {
                throw new IllegalStateException(failure);
            }
            list = owner.get("/conversations").expect(200).body();
        }
        assertThat(list.get("totalItems").asLong()).isEqualTo(1);
        return list.get("items").get(0);
    }

    private static JsonNode messages(Actor owner, String conversation) {
        return owner.get("/conversations/" + conversation + "/messages").expect(200).body().get("items");
    }

    private static String uuid(String compact) {
        return compact.toLowerCase().replaceFirst("(.{8})(.{4})(.{4})(.{4})(.{12})", "$1-$2-$3-$4-$5");
    }

    @Test
    void shouldReceiveEachMessageOnceAndReplyInsideTheWindow() {
        var line = connect(register());
        String event = message("wamid.a" + line.number, "5511988887777", "BR.1", "Olá");
        assertThat(IntStream.range(0, 6).mapToObj(index -> CompletableFuture.supplyAsync(() -> notify(line, event))).toList()
                .stream().map(CompletableFuture::join)).containsOnly(200);

        var conversation = only(line.owner);
        String id = conversation.get("id").asString();
        assertThat(conversation.get("unreadCount").asInt()).isEqualTo(1);
        assertThat(conversation.get("contactName").asString()).isEqualTo("Ana");
        assertThat(messages(line.owner, id).size()).isEqualTo(1);

        var first = line.owner.post("/conversations/" + id + "/messages", Map.of("text", "Oi, Ana"), "reply-0001").expect(201);
        var second = line.owner.post("/conversations/" + id + "/messages", Map.of("text", "Oi, Ana"), "reply-0001").expect(201);
        assertThat(first.text("status")).isEqualTo("SENT");
        assertThat(second.text("id")).isEqualTo(first.text("id"));
        assertThat(META.sent.stream().filter(body -> body.contains(uuid(first.text("id"))))).hasSize(1);
        assertThat(only(line.owner).get("unreadCount").asInt()).isZero();
    }

    @Test
    void shouldRefuseEventsWithoutAValidSignature() {
        var line = connect(register());
        String body = "{\"object\":\"whatsapp_business_account\",\"entry\":[]}";

        assertThat(deliver(body, null)).isEqualTo(403);
        assertThat(deliver(body, sign(body + " "))).isEqualTo(403);
        assertThat(deliver(body, sign(body))).isEqualTo(200);
        assertThat(line.owner.get("/conversations").body().get("totalItems").asLong()).isZero();
        assertThat(call("GET", "/messaging/webhook?hub.mode=subscribe&hub.verify_token=wrong&hub.challenge=1", null, Map.of()).status()).isEqualTo(403);
        assertThat(call("GET", "/messaging/webhook?hub.mode=subscribe&hub.verify_token=verify-me&hub.challenge=42", null, Map.of()).body().asInt()).isEqualTo(42);
    }

    @Test
    void shouldKeepTheNewestDeliveryStateEvenWhenItArrivesBeforeTheAnswer() {
        var line = connect(register());
        notify(line, message("wamid.b" + line.number, "5511988887777", "BR.1", "Oi"));
        String id = only(line.owner).get("id").asString();
        META.beforeAnswer = () -> {
            String sent = META.sent.getLast();
            String ours = sent.replaceAll("(?s).*\"biz_opaque_callback_data\":\"([^\"]+)\".*", "$1");
            notify(line, "\"statuses\":[{\"id\":\"wamid.out" + META.sequence.get() + "\",\"status\":\"read\",\"biz_opaque_callback_data\":\"" + ours + "\"}]");
        };

        var message = line.owner.post("/conversations/" + id + "/messages", Map.of("text", "Pronto")).expect(201);
        assertThat(message.text("status")).isEqualTo("READ");
        notify(line, "\"statuses\":[{\"id\":\"wamid.out" + META.sequence.get() + "\",\"status\":\"delivered\"}]");
        assertThat(messages(line.owner, id).get(0).get("status").asString()).isEqualTo("READ");
    }

    @Test
    void shouldTellRefusalFromDoubt() {
        var line = connect(register());
        notify(line, message("wamid.c" + line.number, "5511988887777", "BR.1", "Oi"));
        String path = "/conversations/" + only(line.owner).get("id").asString() + "/messages";

        META.refuseWith = 131026;
        assertThat(line.owner.post(path, Map.of("text", "1")).expect(201).text("status")).isEqualTo("FAILED");
        META.refuseWith = 0;
        META.dropAnswer = true;
        assertThat(line.owner.post(path, Map.of("text", "2")).expect(201).text("status")).isEqualTo("UNCONFIRMED");
        META.dropAnswer = false;
        META.refuseWith = 190;
        assertThat(line.owner.post(path, Map.of("text", "3")).expect(201).text("status")).isEqualTo("FAILED");
        assertThat(line.owner.get("/message-channels").body().get("channels").get(0).get("status").asString()).isEqualTo("ERROR");
        line.owner.post(path, Map.of("text", "4")).expect(409);
    }

    @Test
    void shouldRequireATemplateOutsideTheWindow() {
        var line = connect(register());
        var owner = line.owner;
        String customer = owner.post("/customers", Map.of("name", "Bruno", "phone", "(11) 97777-6666")).expect(201).text("id");
        var conversation = owner.post("/conversations", Map.of("channelId", line.channel, "customerId", customer)).expect(201);
        String path = "/conversations/" + conversation.text("id");
        assertThat(conversation.text("contactPhone")).isEqualTo("5511977776666");

        assertThat(owner.post(path + "/messages", Map.of("text", "Oi")).expect(422).text("code")).isEqualTo("MESSAGE_WINDOW_CLOSED");
        var templates = owner.get("/message-channels/" + line.channel + "/templates").expect(200).body();
        assertThat(templates.size()).isEqualTo(1);
        owner.post(path + "/templates", Map.of("name", "order_ready", "language", "pt_BR", "values", List.of("Bruno"))).expect(400);
        var sent = owner.post(path + "/templates", Map.of("name", "order_ready", "language", "pt_BR", "values", List.of("Bruno", "42"))).expect(201);

        assertThat(sent.text("body")).startsWith("Olá Bruno, seu pedido 42 está pronto.");
        assertThat(META.sent.getLast()).contains("\"parameter_name\":\"order\"", "\"to\":\"+5511977776666\"");
        owner.post(path + "/messages", Map.of("text", "Oi")).expect(422);
        // The reply comes without the ninth digit and still belongs to the same conversation and customer.
        notify(line, message("wamid.d" + line.number, "551177776666", "BR.7", "Obrigado"));
        assertThat(only(owner).get("customerName").asString()).isEqualTo("Bruno");
        owner.post(path + "/messages", Map.of("text", "Oi")).expect(201);
    }

    @Test
    void shouldTalkToPeopleWhoHideThePhoneAndJoinTheirConversations() {
        var line = connect(register());
        var owner = line.owner;
        owner.post("/conversations", Map.of("channelId", line.channel, "phone", "11966665555")).expect(201);
        notify(line, message("wamid.e" + line.number, null, "BR.hidden", "Sem telefone"));
        assertThat(owner.get("/conversations").body().get("totalItems").asLong()).isEqualTo(2);
        String hidden = owner.get("/conversations?q=Ana").body().get("items").get(0).get("id").asString();
        owner.post("/conversations/" + hidden + "/messages", Map.of("text", "Oi")).expect(201);
        assertThat(META.sent.getLast()).contains("\"recipient\":\"BR.hidden\"").doesNotContain("\"to\":");

        notify(line, message("wamid.f" + line.number, "5511966665555", "BR.hidden", "Agora com telefone"));

        var joined = only(owner);
        assertThat(joined.get("id").asString()).isEqualTo(hidden);
        assertThat(joined.get("contactPhone").asString()).isEqualTo("5511966665555");
        notify(line, "\"messages\":[{\"from_user_id\":\"BR.hidden\",\"id\":\"wamid.g" + line.number
                + "\",\"type\":\"system\",\"system\":{\"type\":\"user_changed_user_id\",\"previous_user_id\":\"BR.hidden\",\"user_id\":\"BR.new\"}}]");
        notify(line, message("wamid.h" + line.number, null, "BR.new", "Mudei"));
        assertThat(only(owner).get("id").asString()).isEqualTo(hidden);
    }

    @Test
    void shouldIsolateAccountsAndNumbers() {
        var line = connect(register());
        var stranger = connect(register());
        notify(line, message("wamid.i" + line.number, "5511988887777", "BR.1", "Particular"));
        String id = only(line.owner).get("id").asString();
        String message = messages(line.owner, id).get(0).get("id").asString();
        var other = stranger.owner;

        assertThat(other.get("/conversations").body().get("totalItems").asLong()).isZero();
        other.get("/conversations/" + id).expect(404);
        other.get("/conversations/" + id + "/messages").expect(404);
        other.post("/conversations/" + id + "/messages", Map.of("text", "x")).expect(404);
        other.get("/messages/" + message + "/media").expect(404);
        other.get("/message-channels/" + line.channel + "/templates").expect(404);
        other.send("DELETE", "/message-channels/" + line.channel, null, null, other.workspace).expect(404);
        // Knowing the token's account does not take a number that already answers for another company.
        other.post("/message-channels/whatsapp/token", Map.of("accessToken", line.token, "accountId", line.account, "phoneNumberId", line.number)).expect(409);
        other.post("/message-channels/whatsapp/token", Map.of("accessToken", stranger.token, "accountId", stranger.account, "phoneNumberId", line.number)).expect(422);
    }

    @Test
    void shouldStoreTheTokenEncryptedAndForgetItWhenDisconnected() throws Exception {
        var line = connect(register());
        try (var admin = superuser(); var statement = admin.prepareStatement("select access_token from message_channels where external_id=?")) {
            statement.setString(1, line.number);
            var rows = statement.executeQuery();
            rows.next();
            assertThat(rows.getString(1)).isNotBlank().doesNotContain(line.token);
            notify(line, message("wamid.j" + line.number, "5511988887777", "BR.1", "Oi"));

            line.owner.send("DELETE", "/message-channels/" + line.channel, null, null, line.owner.workspace).expect(204);

            rows = statement.executeQuery();
            rows.next();
            assertThat(rows.getString(1)).isNull();
        }
        notify(line, message("wamid.k" + line.number, "5511988887777", "BR.1", "Ignorada"));
        String id = only(line.owner).get("id").asString();
        assertThat(messages(line.owner, id).size()).isEqualTo(1);
        line.owner.post("/conversations/" + id + "/messages", Map.of("text", "x")).expect(409);
        var again = line.owner.post("/message-channels/whatsapp/token", Map.of("accessToken", line.token, "accountId", line.account, "phoneNumberId", line.number)).expect(201);
        assertThat(again.text("id")).isEqualTo(line.channel);
    }

    @Test
    void shouldConnectWithTheMetaWindowAndRegisterOnlyNumbersThatLeaveThePhone() {
        var owner = register();
        META.tokens.put("signup-code", new String[]{"77001", "66001"});
        owner.post("/message-channels/whatsapp/signup", Map.of("code", "unknown", "accountId", "77001", "phoneNumberId", "66001")).expect(422);
        owner.post("/message-channels/whatsapp/signup", Map.of("code", "signup-code", "accountId", "77001", "phoneNumberId", "66001")).expect(201);
        assertThat(META.calls).anyMatch(call -> call.startsWith("POST /66001/register")).contains("POST /77001/subscribed_apps");

        var shared = connect(register(), "shared");
        assertThat(META.calls).noneMatch(call -> call.startsWith("POST /" + shared.number + "/register"))
                .anyMatch(call -> call.startsWith("POST /" + shared.number + "/smb_app_data") && call.contains("history"));
    }

    @Test
    void shouldMirrorThePhoneAppAndImportItsHistory() throws Exception {
        var line = connect(register(), "shared");
        notify(line, "history", """
                "history":[{"metadata":{"phase":0},"threads":[{"id":"5511955554444","context":{"wa_id":"5511955554444","user_id":"BR.9"},"messages":[
                {"from":"551140000000","id":"wamid.l%1$s","timestamp":"1739230955","type":"text","text":{"body":"Antiga"},"history_context":{"status":"read"}},
                {"from":"5511955554444","id":"wamid.m%1$s","timestamp":"1739230970","type":"text","text":{"body":"Resposta antiga"},"history_context":{"status":"read"}}]}]}]
                """.formatted(line.number));
        for (int attempt = 0; attempt < 40 && line.owner.get("/conversations").body().get("totalItems").asLong() == 0; attempt++) Thread.sleep(250);
        var imported = only(line.owner);
        assertThat(imported.get("unreadCount").asInt()).isZero();
        assertThat(imported.get("lastMessagePreview").asString()).isEqualTo("Resposta antiga");
        line.owner.post("/conversations/" + imported.get("id").asString() + "/messages", Map.of("text", "x")).expect(422);

        notify(line, "smb_message_echoes", "\"message_echoes\":[{\"from\":\"551140000000\",\"to\":\"5511955554444\",\"to_user_id\":\"BR.9\",\"id\":\"wamid.n"
                + line.number + "\",\"timestamp\":\"" + Instant.now().getEpochSecond() + "\",\"type\":\"text\",\"text\":{\"body\":\"Pelo celular\"}}]");
        assertThat(messages(line.owner, imported.get("id").asString()).get(0).get("direction").asString()).isEqualTo("OUT");
    }

    @Test
    void shouldSendAndOpenFilesSafely() throws Exception {
        var line = connect(register());
        notify(line, """
                "contacts":[{"user_id":"BR.1"}],"messages":[{"from_user_id":"BR.1","id":"wamid.o%s","timestamp":"1","type":"document",
                "document":{"id":"media-1","mime_type":"text/html","filename":"pagina.html"}}]
                """.formatted(line.number));
        String id = only(line.owner).get("id").asString();
        var received = messages(line.owner, id).get(0);
        var file = HTTP.send(HttpRequest.newBuilder(URI.create("http://localhost:" + environment.getProperty("local.server.port") + "/api/v1/messages/"
                + received.get("id").asString() + "/media")).header("Authorization", "Bearer " + line.owner.token).header("X-Workspace-Id", line.owner.workspace).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(file.body()).isEqualTo("file-content");
        assertThat(file.headers().firstValue("Content-Type")).contains("application/octet-stream");
        assertThat(file.headers().firstValue("Content-Disposition").orElse("")).startsWith("attachment");

        notify(line, message("wamid.p" + line.number, null, "BR.1", "Oi"));
        String pdf = Base64.getEncoder().encodeToString("%PDF-1.7 test".getBytes(StandardCharsets.UTF_8));
        var sent = line.owner.post("/conversations/" + id + "/attachments", Map.of("name", "orçamento.pdf", "data", pdf, "caption", "Segue")).expect(201);
        assertThat(sent.text("kind")).isEqualTo("DOCUMENT");
        assertThat(META.sent.getLast()).contains("\"filename\":\"orçamento.pdf\"", "\"id\":\"uploaded\"");
        line.owner.post("/conversations/" + id + "/attachments", Map.of("name", "a.pdf", "data",
                Base64.getEncoder().encodeToString("<script>".getBytes(StandardCharsets.UTF_8)))).expect(422);
    }
}
