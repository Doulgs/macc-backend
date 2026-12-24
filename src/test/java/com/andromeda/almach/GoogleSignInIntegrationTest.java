package com.andromeda.almach;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class GoogleSignInIntegrationTest extends ApiTestSupport {
    private static final String CLIENT = "client.apps.googleusercontent.com";
    private static final HttpServer GOOGLE;
    private static final RSAKey KEY;
    /** The fake token endpoint returns the token registered under each code. */
    private static final Map<String, String> TOKENS = new HashMap<>();
    private static String lastForm = "";

    static {
        try {
            KEY = new RSAKeyGenerator(2048).keyID("google").generate();
            GOOGLE = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            GOOGLE.createContext("/keys", exchange -> {
                byte[] body = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            GOOGLE.createContext("/token", exchange -> {
                lastForm = URLDecoder.decode(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8), StandardCharsets.UTF_8);
                String code = lastForm.replaceAll("^(?:.*&)?code=([^&]*).*$", "$1");
                String token = TOKENS.remove(code);
                byte[] body = (token == null ? "{\"error\":\"invalid_grant\"}" : "{\"id_token\":\"" + token + "\"}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(token == null ? 400 : 200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            GOOGLE.start();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    @DynamicPropertySource
    static void google(DynamicPropertyRegistry registry) {
        String url = "http://127.0.0.1:" + GOOGLE.getAddress().getPort();
        registry.add("almach.google.client-id", () -> CLIENT);
        registry.add("almach.google.client-secret", () -> "secret");
        registry.add("almach.google.token-url", () -> url + "/token");
        registry.add("almach.google.keys-url", () -> url + "/keys");
    }

    private static Map<String, Object> claims(String email) {
        var claims = new HashMap<String, Object>();
        claims.put("iss", "https://accounts.google.com");
        claims.put("aud", CLIENT);
        claims.put("sub", "google-" + email);
        claims.put("email", email);
        claims.put("email_verified", true);
        claims.put("name", "Google Person");
        claims.put("nonce", "nonce");
        claims.put("exp", Date.from(Instant.now().plusSeconds(600)));
        return claims;
    }

    private Response signIn(Map<String, Object> claims) throws Exception {
        return signIn(claims, KEY);
    }

    private Response signIn(Map<String, Object> claims, RSAKey key) throws Exception {
        var set = new JWTClaimsSet.Builder();
        claims.forEach(set::claim);
        var token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("google").build(), set.build());
        token.sign(new RSASSASigner(key));
        String code = UUID.randomUUID().toString();
        TOKENS.put(code, token.serialize());
        return call("POST", "/auth/google", Map.of("code", code, "codeVerifier", "verifier", "nonce", "nonce"), fromAddress(randomAddress()));
    }

    private Response finish(String signupToken) {
        return call("POST", "/auth/google/register", Map.of("signupToken", signupToken, "fullName", "Google Person", "termsVersion", TERMS,
                "workspace", Map.of("legalName", "Google Company")), fromAddress(randomAddress()));
    }

    private static String gmail() {
        return UUID.randomUUID() + "@gmail.com";
    }

    @Test
    void shouldRegisterANewPersonAndSignInWithTheSameIdentity() throws Exception {
        String email = gmail();
        var pending = signIn(claims(email)).expect(200);
        assertThat(pending.text("email")).isEqualTo(email);
        assertThat(lastForm).contains("code_verifier=verifier", "redirect_uri=http://localhost:3000/api/auth/google/callback");
        call("GET", "/auth/me", null, Map.of("Authorization", "Bearer " + pending.text("signupToken"))).expect(401);

        var owner = actor(finish(pending.text("signupToken")).expect(201).body(), email);
        assertThat(owner.get("/auth/me").body().get("user").get("emailVerifiedAt").isNull()).isFalse();
        finish(pending.text("signupToken")).expect(409);

        var renamed = claims(email);
        renamed.put("email", gmail());
        assertThat(signIn(renamed).expect(200).text("accountSlug")).isEqualTo(owner.slug);
    }

    @Test
    void shouldLinkAnExistingAccountOnlyWhenBothSidesProveTheAddress() throws Exception {
        var owner = register();
        var claims = claims(owner.email);
        claims.put("hd", "example.test");
        assertThat(signIn(claims).expect(409).text("code")).isEqualTo("GOOGLE_EMAIL_UNCONFIRMED");
        try (var admin = superuser(); var statement = admin.prepareStatement("update users set email_verified_at=now() where email=?")) {
            statement.setString(1, owner.email);
            statement.executeUpdate();
        }
        assertThat(signIn(claims(owner.email)).expect(409).text("code")).isEqualTo("GOOGLE_PASSWORD_REQUIRED");

        assertThat(signIn(claims).expect(200).text("accountSlug")).isEqualTo(owner.slug);
        assertThat(signIn(claims(owner.email)).expect(200).text("accountSlug")).isEqualTo(owner.slug);
    }

    @Test
    void shouldRefuseTokensThatWereNotIssuedForThisSignIn() throws Exception {
        for (var change : Map.<String, Object>of("aud", "another", "iss", "https://evil.test", "nonce", "other",
                "email_verified", false, "exp", Date.from(Instant.now().minusSeconds(600))).entrySet()) {
            var claims = claims(gmail());
            claims.put(change.getKey(), change.getValue());
            assertThat(signIn(claims).status()).as(change.getKey()).isEqualTo(401);
        }
        signIn(claims(gmail()), new RSAKeyGenerator(2048).keyID("google").generate()).expect(401);
        call("POST", "/auth/google", Map.of("code", "unknown", "codeVerifier", "v", "nonce", "n"), fromAddress(randomAddress())).expect(401);
        finish("not-a-token").expect(401);
    }
}
