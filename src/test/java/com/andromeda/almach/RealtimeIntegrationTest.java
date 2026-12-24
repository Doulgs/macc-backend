package com.andromeda.almach;

import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

class RealtimeIntegrationTest extends ApiTestSupport {
    private static final String SECRET = "integration-test-realtime-secret-32";
    private static final List<String> PUBLISHED = new CopyOnWriteArrayList<>();
    private static final HttpServer CENTRIFUGO;
    private static volatile int answer = 200;

    static {
        try {
            CENTRIFUGO = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            CENTRIFUGO.createContext("/api", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if ("key".equals(exchange.getRequestHeaders().getFirst("X-API-Key"))) PUBLISHED.add(exchange.getRequestURI().getPath() + " " + body);
                byte[] reply = "{\"result\":{}}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(answer, reply.length);
                exchange.getResponseBody().write(reply);
                exchange.close();
            });
            CENTRIFUGO.start();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    @DynamicPropertySource
    static void realtime(DynamicPropertyRegistry registry) {
        registry.add("almach.realtime.api-url", () -> "http://127.0.0.1:" + CENTRIFUGO.getAddress().getPort() + "/api");
        registry.add("almach.realtime.api-key", () -> "key");
        registry.add("almach.realtime.token-secret", () -> SECRET);
    }

    private static List<String> events(Actor owner, String type) {
        return PUBLISHED.stream().filter(body -> body.contains(":" + owner.workspace + "\"") && body.contains("\"type\":\"" + type + "\"")).toList();
    }

    private static String key(String event) {
        return event.replaceAll(".*\"idempotency_key\":\"([^\"]+).*", "$1");
    }

    @Test
    void shouldAnnounceEachSaleChangeOnce() throws Exception {
        var owner = register();
        var input = owner.sale("50.00", 1);
        String sale = owner.post("/sales", input, "realtime-sale").expect(201).text("id");
        owner.post("/sales", input, "realtime-sale").expect(201);
        owner.post("/sales/" + sale + "/confirm", Map.of("version", 0), "realtime-confirm").expect(200);
        owner.post("/sales/" + sale + "/confirm", Map.of("version", 0), "realtime-confirm").expect(200);
        owner.post("/sales/" + sale + "/confirm", Map.of("version", 0)).expect(409);
        for (int attempt = 0; attempt < 40 && events(owner, "sale.changed").size() < 2; attempt++) Thread.sleep(50);
        Thread.sleep(200);

        var events = events(owner, "sale.changed");

        assertThat(events).hasSize(2);
        assertThat(events.get(0)).contains("\"channel\":\"sales:" + owner.workspace + "\"", "\"status\":\"DRAFT\"");
        assertThat(events.get(1)).contains("\"status\":\"CONFIRMED\"");
        assertThat(key(events.get(0))).isNotEqualTo(key(events.get(1)));
    }

    @Test
    void shouldKeepSellingWhenRealtimeIsDown() {
        var owner = register();
        answer = 500;
        try {
            owner.post("/sales", owner.sale("10.00", 1)).expect(201);
        } finally {
            answer = 200;
        }
    }

    @Test
    void shouldGiveAccessOnlyToTheTopicsOfThePersonAndOfTheCompany() throws Exception {
        var owner = register();
        var stranger = register();
        var access = owner.get("/realtime").expect(200).body();

        var token = SignedJWT.parse(access.get("topics").get("sales").get("token").asString());
        assertThat(token.verify(new MACVerifier(SECRET))).isTrue();
        assertThat(token.getJWTClaimsSet().getStringClaim("channel")).isEqualTo("sales:" + owner.workspace);
        assertThat(SignedJWT.parse(access.get("token").asString()).getJWTClaimsSet().getClaim("channel")).isNull();
        stranger.send("GET", "/realtime", null, null, owner.workspace).expect(403);
        call("GET", "/realtime", null, Map.of()).expect(401);

        try (var connection = superuser(); var statement = connection.prepareStatement("""
                update account_features set enabled=false where replace(tenant::text,'-','')=lower(?)
                  and feature_id=(select id from features where feature_key='SALES')
                """)) {
            statement.setString(1, owner.account);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
        var topics = owner.get("/realtime").expect(200).body().get("topics");
        assertThat(topics.has("sales")).isFalse();
        assertThat(topics.has("messages")).isTrue();
    }

    @Test
    void shouldCloseTheScreensOfAPersonWhoLosesAccess() throws Exception {
        var owner = register();
        var invitation = owner.post("/invitations", Map.of("email", UUID.randomUUID() + "@example.test", "workspaceId", owner.workspace, "role", "SALES")).expect(201);
        String url = invitation.text("inviteUrl");
        call("POST", "/invitations/accept", Map.of("accountSlug", owner.slug, "token", url.substring(url.lastIndexOf('/') + 1, url.indexOf('?')),
                "fullName", "Seller", "password", PASSWORD, "termsVersion", TERMS), fromAddress(randomAddress())).expect(200);
        String user = null;
        for (var member : owner.get("/memberships").expect(200).body().get("items")) {
            if (!member.get("role").asString().equals("SALES")) continue;
            user = member.get("userId").asString();
            owner.patch("/memberships/" + member.get("id").asString(), Map.of("status", "REVOKED")).expect(200);
        }
        Thread.sleep(400);
        String revoked = user;
        assertThat(revoked).isNotNull();
        assertThat(PUBLISHED).anyMatch(call -> call.startsWith("/api/disconnect") && call.contains(revoked));
    }
}
