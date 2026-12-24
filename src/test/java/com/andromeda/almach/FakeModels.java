package com.andromeda.almach;

import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** Answers like the three model APIs. The script decides the answer from the last thing that it received. */
class FakeModels {
    static final String KEY = "platform-key";
    final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    final List<String> keys = new CopyOnWriteArrayList<>();
    volatile Function<JsonNode, Object> script = request -> "Oi";
    volatile int status = 200;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpServer server;

    /** An ability that the model wants to use. */
    record Use(String name, Map<String, Object> input) {
    }

    FakeModels() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String key = exchange.getRequestHeaders().containsKey("X-Api-Key") ? exchange.getRequestHeaders().getFirst("X-Api-Key")
                        : String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")).replace("Bearer ", "");
                byte[] body = exchange.getRequestBody().readAllBytes();
                int code = key.startsWith("wrong") ? 401 : status;
                Object answer = Map.of("type", "error", "error", Map.of("type", "api_error", "message", "fake"));
                if (code == 200 && path.endsWith("/models")) answer = Map.of("has_more", false, "data", List.of(
                        Map.of("type", "model", "id", "gpt-fake", "display_name", "Fake", "created_at", "2026-01-01T00:00:00Z")));
                else if (code == 200) {
                    var request = json.readTree(body);
                    requests.add(request);
                    keys.add(key);
                    var result = script.apply(request);
                    answer = path.endsWith("/v1/messages") ? anthropic(result) : path.endsWith("/responses") ? openAi(result) : chat(result);
                }
                byte[] reply = json.writeValueAsBytes(answer);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(code, reply.length);
                exchange.getResponseBody().write(reply);
                exchange.close();
            });
            server.start();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    JsonNode last() {
        return requests.getLast();
    }

    private Object anthropic(Object result) {
        Object thinking = Map.of("type", "thinking", "thinking", "", "signature", "signed");
        Object content = result instanceof Use use ? Map.of("type", "tool_use", "id", "toolu_" + requests.size(), "name", use.name, "input", use.input)
                : Map.of("type", "text", "text", result);
        return Map.of("id", "msg_1", "type", "message", "role", "assistant", "model", "claude-opus-5-6", "content", List.of(thinking, content),
                "stop_reason", result instanceof Use ? "tool_use" : "end_turn",
                "usage", Map.of("input_tokens", 1000, "output_tokens", 100, "cache_read_input_tokens", 10_000, "cache_creation_input_tokens", 0));
    }

    private Object openAi(Object result) {
        Object item = result instanceof Use use ? Map.of("type", "function_call", "id", "fc", "call_id", "call_" + requests.size(), "name", use.name,
                "arguments", json.writeValueAsString(use.input))
                : Map.of("type", "message", "role", "assistant", "content", List.of(Map.of("type", "output_text", "text", result)));
        return Map.of("id", "resp", "status", "completed", "output", List.of(Map.of("type", "reasoning", "id", "rs", "encrypted_content", "sealed"), item),
                "usage", Map.of("input_tokens", 2000, "output_tokens", 100, "input_tokens_details", Map.of("cached_tokens", 1000)));
    }

    private Object chat(Object result) {
        Object message = result instanceof Use use ? Map.of("role", "assistant", "content", "", "tool_calls", List.of(Map.of("id", "call_" + requests.size(),
                "type", "function", "extra_content", Map.of("google", Map.of("thought_signature", "signed")), "function",
                Map.of("name", use.name, "arguments", json.writeValueAsString(use.input))))) : Map.of("role", "assistant", "content", result);
        return Map.of("choices", List.of(Map.of("message", message, "finish_reason", result instanceof Use ? "tool_calls" : "stop")),
                "usage", Map.of("prompt_tokens", 1000, "completion_tokens", 100, "total_tokens", 1300));
    }
}
