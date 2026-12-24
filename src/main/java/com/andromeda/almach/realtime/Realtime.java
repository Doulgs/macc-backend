package com.andromeda.almach.realtime;

import com.andromeda.almach.shared.Identifiers;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

/**
 * Tells open screens what changed, through Centrifugo. An event leaves only after its transaction is committed and never
 * makes the operation fail: the database is the truth, and a screen that misses an event reads it again.
 */
@Component
public class Realtime {
    private static final Logger LOG = LoggerFactory.getLogger(Realtime.class);
    private static final Duration TOKEN_VALIDITY = Duration.ofMinutes(10);
    private static final int ATTEMPTS = 3;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(1)).build();
    private final ThreadPoolExecutor sender;
    private final ObjectMapper json;
    private final String apiUrl;
    private final String apiKey;
    private final byte[] secret;
    private final String publicUrl;

    Realtime(ObjectMapper json, @Value("${almach.realtime.api-url}") String apiUrl, @Value("${almach.realtime.api-key}") String apiKey,
             @Value("${almach.realtime.token-secret}") String secret, @Value("${almach.realtime.public-url}") String publicUrl) {
        this.json = json;
        this.apiUrl = apiUrl.replaceAll("/+$", "");
        this.apiKey = apiKey;
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
        this.publicUrl = publicUrl;
        if (enabled() && this.secret.length < 32) throw new IllegalStateException("REALTIME_TOKEN_SECRET requires at least 32 characters");
        // One thread keeps the order of the events. The limit protects the memory while Centrifugo is away.
        sender = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(5_000),
                Thread.ofPlatform().name("realtime").daemon().factory(), (task, pool) -> LOG.warn("Realtime queue is full, event dropped"));
    }

    public boolean enabled() {
        return !apiUrl.isBlank() && !apiKey.isBlank() && secret.length > 0;
    }

    String publicUrl() {
        return publicUrl;
    }

    static String channel(String topic, UUID workspace) {
        return topic + ":" + Identifiers.format(workspace);
    }

    static String channel(String topic, UUID workspace, UUID user) {
        return channel(topic, workspace) + "-" + Identifiers.format(user);
    }

    String connectionToken(UUID user) {
        return token(user, null);
    }

    String subscriptionToken(UUID user, String channel) {
        return token(user, channel);
    }

    /**
     * @param key identifies this exact change, so a repeated delivery is discarded by Centrifugo
     */
    public void publish(String topic, UUID workspace, String type, String key, Map<String, Object> data) {
        publish(channel(topic, workspace), type, key, data);
    }

    /** Only the screens of this person in this company. */
    public void publish(String topic, UUID workspace, UUID user, String type, String key, Map<String, Object> data) {
        publish(channel(topic, workspace, user), type, key, data);
    }

    private void publish(String channel, String type, String key, Map<String, Object> data) {
        if (!enabled()) return;
        var event = new LinkedHashMap<String, Object>();
        event.put("type", type);
        event.put("data", data);
        var request = new LinkedHashMap<String, Object>();
        request.put("channel", channel);
        request.put("idempotency_key", type + ":" + key);
        request.put("data", event);
        // Written now: the content belongs to this transaction, not to the moment it is sent.
        String body = json.writeValueAsString(request);
        afterCommit(() -> sender.execute(() -> send("publish", body)));
    }

    /** Closes the open screens of a person whose access changed. They reconnect only with what is still allowed. */
    public void disconnect(UUID user) {
        if (!enabled()) return;
        String body = json.writeValueAsString(Map.of("user", Identifiers.format(user)));
        afterCommit(() -> sender.execute(() -> send("disconnect", body)));
    }

    private static void afterCommit(Runnable task) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            task.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                task.run();
            }
        });
    }

    private void send(String method, String body) {
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                var response = http.send(HttpRequest.newBuilder(URI.create(apiUrl + "/" + method)).timeout(Duration.ofSeconds(2))
                        .header("Content-Type", "application/json").header("X-API-Key", apiKey)
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200 && !json.readTree(response.body()).has("error")) return;
                LOG.warn("Realtime refused {}: status={}", method, response.statusCode());
                if (response.statusCode() < 500) return;
            } catch (IOException | RuntimeException failure) {
                if (attempt == ATTEMPTS) LOG.warn("Realtime unavailable on {}: {}", method, failure.getClass().getSimpleName());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private String token(UUID user, String channel) {
        var claims = new JWTClaimsSet.Builder().subject(Identifiers.format(user)).expirationTime(Date.from(Instant.now().plus(TOKEN_VALIDITY)));
        if (channel != null) claims.claim("channel", channel);
        try {
            var token = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims.build());
            token.sign(new MACSigner(secret));
            return token.serialize();
        } catch (JOSEException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @PreDestroy
    void close() throws InterruptedException {
        sender.shutdown();
        if (!sender.awaitTermination(3, TimeUnit.SECONDS)) sender.shutdownNow();
    }
}
