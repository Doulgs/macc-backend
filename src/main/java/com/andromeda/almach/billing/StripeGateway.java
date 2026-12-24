package com.andromeda.almach.billing;

import com.andromeda.almach.shared.ApiError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.stream.Collectors;

/** The few Stripe operations that billing uses. The API version is pinned, so an account upgrade cannot change replies. */
@Component
class StripeGateway {
    private static final Logger LOG = LoggerFactory.getLogger(StripeGateway.class);
    private static final String API_VERSION = "2025-03-31.basil";
    private static final long SIGNATURE_TOLERANCE_SECONDS = 300;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json;
    private final String key;
    private final String webhookSecret;
    private final String baseUrl;

    StripeGateway(ObjectMapper json, @Value("${almach.billing.stripe-key}") String key,
                  @Value("${almach.billing.stripe-webhook-secret}") String webhookSecret,
                  @Value("${almach.billing.stripe-url}") String baseUrl) {
        this.json = json;
        this.key = key;
        this.webhookSecret = webhookSecret;
        this.baseUrl = baseUrl;
    }

    static String text(JsonNode node, String field) {
        var value = node.path(field);
        return value.isString() ? value.asString() : null;
    }

    JsonNode get(String path) {
        return send(request(path).GET().build());
    }

    JsonNode post(String path, Map<String, String> form, String idempotencyKey) {
        var request = request(path).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encode(form)));
        if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
        return send(request.build());
    }

    static String encode(Map<String, String> form) {
        return form.entrySet().stream().map(entry -> URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8)).collect(Collectors.joining("&"));
    }

    /** Verifies the signature over the original body before reading it. */
    JsonNode event(String body, String signature) {
        if (webhookSecret.isBlank() || signature == null) throw ApiError.bad("Assinatura inválida.");
        String timestamp = "";
        boolean valid = false;
        for (String part : signature.split(",")) {
            if (part.startsWith("t=")) timestamp = part.substring(2);
        }
        if (!timestamp.matches("[0-9]{1,12}")
                || Math.abs(Instant.now().getEpochSecond() - Long.parseLong(timestamp)) > SIGNATURE_TOLERANCE_SECONDS)
            throw ApiError.bad("Assinatura inválida.");
        byte[] expected = sign(webhookSecret, timestamp + "." + body).getBytes(StandardCharsets.UTF_8);
        for (String part : signature.split(",")) {
            valid |= part.startsWith("v1=") && MessageDigest.isEqual(expected, part.substring(3).getBytes(StandardCharsets.UTF_8));
        }
        if (!valid) throw ApiError.bad("Assinatura inválida.");
        try {
            return json.readTree(body);
        } catch (JacksonException invalid) {
            throw ApiError.bad("Evento inválido.");
        }
    }

    private static String sign(String secret, String payload) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(baseUrl + "/v1/" + path)).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + key).header("Stripe-Version", API_VERSION);
    }

    private JsonNode send(HttpRequest request) {
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            var body = json.readTree(response.body());
            if (response.statusCode() < 300) return body;
            var error = body.path("error");
            LOG.warn("Stripe refused {} {}: status={} type={} code={} request={}", request.method(), request.uri().getPath(),
                    response.statusCode(), text(error, "type"), text(error, "code"),
                    response.headers().firstValue("Request-Id").orElse(null));
            if (response.statusCode() == 402)
                throw ApiError.invalid("O pagamento foi recusado. Atualize a forma de pagamento e tente novamente.");
        } catch (IOException | JacksonException failure) {
            LOG.warn("Stripe unavailable on {} {}: {}", request.method(), request.uri().getPath(), failure.getClass().getSimpleName());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        throw new ApiError(HttpStatus.BAD_GATEWAY, "BILLING_UNAVAILABLE",
                "Cobrança indisponível no momento. Tente novamente em instantes.");
    }
}
