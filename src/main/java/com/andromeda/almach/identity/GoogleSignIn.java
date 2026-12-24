package com.andromeda.almach.identity;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.SecurityConfig;
import com.nimbusds.jose.jwk.RSAKey;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** OpenID Connect with Google: authorization code with PKCE. Without a client ID and secret, the option does not exist. */
@Component
class GoogleSignIn {
    private static final Set<String> ISSUERS = Set.of("https://accounts.google.com", "accounts.google.com");
    /** Differs from the API audience, so this token never works as an access token. */
    private static final String SIGNUP_AUDIENCE = "almach-google-signup";
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json;
    private final JwtEncoder encoder;
    private final JwtDecoder googleTokens;
    private final JwtDecoder signupTokens;
    private final String clientId;
    private final String clientSecret;
    private final String authorizationUrl;
    private final String tokenUrl;

    GoogleSignIn(ObjectMapper json, JwtEncoder encoder, RSAKey key,
                 @Value("${almach.google.client-id}") String clientId, @Value("${almach.google.client-secret}") String clientSecret,
                 @Value("${almach.google.authorization-url}") String authorizationUrl,
                 @Value("${almach.google.token-url}") String tokenUrl, @Value("${almach.google.keys-url}") String keysUrl) throws Exception {
        this.json = json;
        this.encoder = encoder;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.authorizationUrl = authorizationUrl;
        this.tokenUrl = tokenUrl;
        this.googleTokens = NimbusJwtDecoder.withJwkSetUri(keysUrl).build();
        this.signupTokens = NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey()).build();
    }

    boolean enabled() {
        return !clientId.isBlank() && !clientSecret.isBlank();
    }

    /** Public settings that the browser needs to open the Google page. */
    Map<String, String> options() {
        return Map.of("clientId", clientId, "authorizationUrl", authorizationUrl);
    }

    Person authenticate(String code, String verifier, String nonce, String redirectUri) {
        if (!enabled()) throw ApiError.missing();
        var form = Map.of("grant_type", "authorization_code", "code", code, "code_verifier", verifier,
                "redirect_uri", redirectUri, "client_id", clientId, "client_secret", clientSecret);
        String token = exchange(form.entrySet().stream().map(entry -> URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8)).collect(Collectors.joining("&")));
        Jwt identity;
        try {
            identity = googleTokens.decode(token);
        } catch (JwtException invalid) {
            LoggerFactory.getLogger(GoogleSignIn.class).warn("Google identity token refused: {}", invalid.getClass().getSimpleName());
            throw failed();
        }
        String email = identity.getClaimAsString("email");
        if (!ISSUERS.contains(identity.getClaimAsString("iss")) || !List.of(clientId).equals(identity.getAudience())
                || !nonce.equals(identity.getClaimAsString("nonce")) || identity.getSubject() == null || identity.getExpiresAt() == null
                || email == null || email.length() > 254 || !"true".equals(String.valueOf(identity.getClaims().get("email_verified")))) {
            throw failed();
        }
        email = AuthService.normalizedEmail(email);
        // For other domains, the address may have changed hands since Google verified it.
        boolean authoritative = email.endsWith("@gmail.com") || identity.getClaimAsString("hd") != null;
        return new Person(identity.getSubject(), email, name(identity.getClaimAsString("name")), authoritative);
    }

    private String exchange(String form) {
        try {
            var response = http.send(HttpRequest.newBuilder(URI.create(tokenUrl)).timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
            var body = json.readTree(response.body());
            if (response.statusCode() == 200 && body.path("id_token").isString()) return body.path("id_token").asString();
            LoggerFactory.getLogger(GoogleSignIn.class).warn("Google refused the code: status={} error={}",
                    response.statusCode(), body.path("error").asString(""));
        } catch (IOException | JacksonException failure) {
            LoggerFactory.getLogger(GoogleSignIn.class).warn("Google unavailable: {}", failure.getClass().getSimpleName());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        throw failed();
    }

    /** Carries the verified identity until the person informs the company and accepts the terms. */
    String signupToken(Person person) {
        Instant now = Instant.now();
        return encoder.encode(JwtEncoderParameters.from(JwtClaimsSet.builder().issuer(SecurityConfig.ISSUER)
                .audience(List.of(SIGNUP_AUDIENCE)).subject(person.subject()).issuedAt(now).expiresAt(now.plus(Duration.ofMinutes(20)))
                .claim("email", person.email()).claim("name", person.name()).build())).getTokenValue();
    }

    Person readSignup(String token) {
        try {
            var claims = signupTokens.decode(token);
            if (!List.of(SIGNUP_AUDIENCE).equals(claims.getAudience())) throw expired();
            return new Person(claims.getSubject(), claims.getClaimAsString("email"), claims.getClaimAsString("name"), true);
        } catch (JwtException invalid) {
            throw expired();
        }
    }

    private static String name(String value) {
        if (value == null) return "";
        String name = value.strip();
        return name.substring(0, Math.min(160, name.length()));
    }

    private static ApiError failed() {
        return new ApiError(HttpStatus.UNAUTHORIZED, "GOOGLE_FAILED", "Não foi possível entrar com o Google. Tente novamente.");
    }

    private static ApiError expired() {
        return new ApiError(HttpStatus.UNAUTHORIZED, "GOOGLE_SIGNUP_EXPIRED", "O tempo para concluir o cadastro terminou. Continue com o Google novamente.");
    }

    record Person(String subject, String email, String name, boolean authoritative) {
    }
}
