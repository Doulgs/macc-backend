package com.andromeda.almach.assistant;

import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/** Calls to the providers that have only an HTTP API here. Addresses come from the settings of the server, never from a person. */
@Component
class HttpModels {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json;

    HttpModels(ObjectMapper json) {
        this.json = json;
    }

    Map<String, Object> send(String url, String key, Object body) {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(3)).header("Authorization", "Bearer " + key);
        if (body == null) request.GET();
        else request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        for (int attempt = 0; ; attempt++) {
            int status = 503;
            try {
                var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
                status = response.statusCode();
                if (status == 200) return ToolCatalog.map(json.readValue(response.body(), Object.class));
            } catch (IOException | JacksonException failure) {
                LoggerFactory.getLogger(HttpModels.class).warn("Model provider unreachable: {}", failure.getClass().getSimpleName());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw ModelProvider.Failure.status(503);
            }
            // An answer has no effect outside, so asking again is safe.
            if (attempt == 0 && (status == 429 || status >= 500)) {
                pause();
                continue;
            }
            LoggerFactory.getLogger(HttpModels.class).warn("Model provider {} answered {}", URI.create(url).getHost(), status);
            throw ModelProvider.Failure.status(status);
        }
    }

    Map<String, Object> arguments(Object text) {
        try {
            return ToolCatalog.map(json.readValue(String.valueOf(text), Object.class));
        } catch (JacksonException invalid) {
            return Map.of();
        }
    }

    private static void pause() {
        try {
            Thread.sleep(1_500);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
