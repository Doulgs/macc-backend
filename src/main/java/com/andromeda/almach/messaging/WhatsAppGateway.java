package com.andromeda.almach.messaging;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.SecretBox;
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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** The WhatsApp Cloud API operations that messaging uses. */
@Component
class WhatsAppGateway {
    static final int MAX_MEDIA_BYTES = 16 * 1024 * 1024;
    private static final Logger LOG = LoggerFactory.getLogger(WhatsAppGateway.class);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json;
    private final SecretBox secrets;
    private final String appId;
    private final String appSecret;
    private final String configurationId;
    private final String verifyToken;
    private final String version;
    private final String baseUrl;

    WhatsAppGateway(ObjectMapper json, SecretBox secrets, @Value("${almach.meta.app-id}") String appId,
                    @Value("${almach.meta.app-secret}") String appSecret, @Value("${almach.meta.signup-configuration-id}") String configurationId,
                    @Value("${almach.meta.verify-token}") String verifyToken, @Value("${almach.meta.api-version}") String version,
                    @Value("${almach.meta.api-url}") String baseUrl) {
        this.json = json;
        this.secrets = secrets;
        this.appId = appId;
        this.appSecret = appSecret;
        this.configurationId = configurationId;
        this.verifyToken = verifyToken;
        this.version = version;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
    }

    static String text(JsonNode node, String field) {
        var value = node.path(field);
        return value.isString() && !value.asString().isBlank() ? value.asString() : null;
    }

    boolean enabled() {
        return !appId.isBlank() && !appSecret.isBlank() && secrets.enabled();
    }

    /** The guided connection needs a login configuration approved by Meta for this app. */
    boolean signupEnabled() {
        return enabled() && !configurationId.isBlank();
    }

    String appId() {
        return appId;
    }

    String configurationId() {
        return configurationId;
    }

    String version() {
        return version;
    }

    boolean verifies(String token) {
        return !verifyToken.isBlank() && token != null
                && MessageDigest.isEqual(verifyToken.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }

    /** The signature covers the original bytes, so it is checked before the body is read. */
    boolean signed(byte[] body, String signature) {
        return enabled() && signature != null && signature.startsWith("sha256=") && MessageDigest.isEqual(
                hmac(body).getBytes(StandardCharsets.UTF_8), signature.substring(7).getBytes(StandardCharsets.UTF_8));
    }

    JsonNode exchange(String code) {
        return send(request("oauth/access_token", Map.of("client_id", appId, "client_secret", appSecret, "code", code), null).GET().build());
    }

    JsonNode get(String path, Map<String, String> query, String token) {
        return send(request(path, query, token).GET().build());
    }

    JsonNode post(String path, Object body, String token) {
        return send(request(path, Map.of(), token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build());
    }

    void unsubscribe(String accountId, String token) {
        send(request(accountId + "/subscribed_apps", Map.of(), token).DELETE().build());
    }

    String upload(String phoneNumberId, byte[] content, String type, String name, String token) {
        String boundary = "almach-" + UUID.randomUUID();
        var body = new ByteArrayOutputStream();
        body.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"messaging_product\"\r\n\r\nwhatsapp\r\n--" + boundary
                + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name.replaceAll("[^A-Za-z0-9._-]", "_")
                + "\"\r\nContent-Type: " + type + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.writeBytes(content);
        body.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        var reply = send(request(phoneNumberId + "/media", Map.of(), token).timeout(Duration.ofSeconds(30))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build());
        String id = text(reply, "id");
        if (id == null) throw new Refused(0, "O WhatsApp não aceitou o arquivo.");
        return id;
    }

    /** Downloads a file that Meta keeps for a few days. The link lasts minutes, so it is always asked for again. */
    byte[] download(String mediaId, String token) {
        var file = get(mediaId, Map.of(), token);
        String url = text(file, "url");
        if (url == null) throw new Refused(0, "Arquivo indisponível no WhatsApp.");
        URI address = URI.create(url);
        // The token goes with the request, so it is only sent to Meta.
        if (!url.startsWith(baseUrl + "/") && !("https".equals(address.getScheme()) && address.getHost() != null
                && (address.getHost().endsWith(".fbsbx.com") || address.getHost().endsWith(".facebook.com") || address.getHost().endsWith(".whatsapp.net"))))
            throw new Refused(0, "Endereço de arquivo recusado.");
        try {
            var response = http.send(HttpRequest.newBuilder(address).timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream stream = response.body()) {
                if (response.statusCode() != 200) throw new Refused(response.statusCode(), "Arquivo indisponível no WhatsApp.");
                byte[] content = stream.readNBytes(MAX_MEDIA_BYTES + 1);
                if (content.length > MAX_MEDIA_BYTES) throw new TooLarge();
                return content;
            }
        } catch (IOException failure) {
            throw new Unavailable();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Unavailable();
        }
    }

    private HttpRequest.Builder request(String path, Map<String, String> query, String token) {
        var parameters = new java.util.LinkedHashMap<>(query);
        if (token != null) parameters.put("appsecret_proof", hmac(token.getBytes(StandardCharsets.UTF_8)));
        String search = parameters.entrySet().stream().map(entry -> URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8)).collect(Collectors.joining("&"));
        var request = HttpRequest.newBuilder(URI.create(baseUrl + "/" + version + "/" + path + (search.isEmpty() ? "" : "?" + search)))
                .timeout(Duration.ofSeconds(12));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return request;
    }

    private JsonNode send(HttpRequest request) {
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode body;
            try {
                body = json.readTree(response.body());
            } catch (JacksonException unreadable) {
                throw new Unavailable();
            }
            if (response.statusCode() < 300) return body;
            var error = body.path("error");
            int code = error.path("code").asInt(0);
            LOG.warn("Meta refused {} {}: status={} code={} subcode={} trace={}", request.method(), request.uri().getPath(),
                    response.statusCode(), code, error.path("error_subcode").asInt(0), text(error, "fbtrace_id"));
            if (response.statusCode() >= 500) throw new Unavailable();
            throw new Refused(code, WhatsAppErrors.describe(code));
        } catch (IOException failure) {
            LOG.warn("Meta unavailable on {} {}: {}", request.method(), request.uri().getPath(), failure.getClass().getSimpleName());
            throw new Unavailable();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Unavailable();
        }
    }

    private String hmac(byte[] value) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(appSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value));
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    /** Meta answered no: the operation did not happen. */
    static final class Refused extends RuntimeException {
        final int code;

        Refused(int code, String detail) {
            super(detail);
            this.code = code;
        }

        ApiError asApiError() {
            return new ApiError(HttpStatus.UNPROCESSABLE_CONTENT, "CHANNEL_REFUSED", getMessage());
        }
    }

    /** No clear answer: the operation may have happened. */
    static final class Unavailable extends RuntimeException {
        ApiError asApiError() {
            return new ApiError(HttpStatus.BAD_GATEWAY, "CHANNEL_UNAVAILABLE", "O WhatsApp não respondeu. Tente novamente em instantes.");
        }
    }

    static final class TooLarge extends RuntimeException {
    }
}
