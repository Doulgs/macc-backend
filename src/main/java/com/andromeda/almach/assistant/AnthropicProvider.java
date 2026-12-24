package com.andromeda.almach.assistant;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.MessageCreateParams;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Component
class AnthropicProvider implements ModelProvider {
    /** These models can decline a request by mistake; the API then answers with another model at once. */
    private static final Set<String> FALLBACKS = Set.of("claude-opus-5-6", "claude-opus-5-5", "claude-opus-5", "claude-sonnet-5-6", "claude-sonnet-5-5",
            "claude-fable-5-2", "claude-fable-5-1");
    private static final int MAX_CLIENTS = 200;
    private final Map<List<String>, AnthropicClient> clients = new ConcurrentHashMap<>();

    @Override
    public Reply ask(Request request) {
        var cache = Map.of("type", "ephemeral");
        var tools = request.tools().stream().map(tool -> Map.of("name", tool.name(), "description", tool.description(), "input_schema", tool.schema())).toList();
        var builder = MessageCreateParams.builder().model(request.model()).maxTokens(MAX_OUTPUT)
                .messages(JsonValue.from(request.transcript()))
                .putAdditionalBodyProperty("system", JsonValue.from(List.of(Map.of("type", "text", "text", request.system(), "cache_control", cache))))
                .putAdditionalBodyProperty("tools", JsonValue.from(tools))
                .putAdditionalBodyProperty("cache_control", JsonValue.from(cache));
        if (FALLBACKS.contains(request.model())) builder.addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01).fallbacksDefault();
        try {
            var message = ToolCatalog.map(JsonValue.from(client(request.url(), request.key()).beta().messages().create(builder.build())).convert(Map.class));
            var content = ToolCatalog.list(message.get("content"));
            var text = new StringBuilder();
            var calls = new ArrayList<Call>();
            for (var item : content) {
                var block = ToolCatalog.map(item);
                if ("text".equals(block.get("type"))) text.append(block.get("text"));
                if ("tool_use".equals(block.get("type")))
                    calls.add(new Call((String) block.get("id"), (String) block.get("name"), ToolCatalog.map(block.get("input"))));
            }
            String stop = String.valueOf(message.get("stop_reason"));
            if (stop.equals("refusal")) throw new Failure("O modelo recusou este pedido. Tente escrever de outra forma.");
            // A call cut by the limit is incomplete and must not run.
            if (!stop.equals("tool_use")) calls.clear();
            var usage = ToolCatalog.map(message.get("usage"));
            long cached = number(usage, "cache_read_input_tokens");
            long written = number(usage, "cache_creation_input_tokens");
            return new Reply(text.toString(), calls, List.of(Map.of("role", "assistant", "content", content)),
                    new Usage(number(usage, "input_tokens") + cached + written, cached, written, number(usage, "output_tokens")));
        } catch (AnthropicException failure) {
            throw failure(failure);
        }
    }

    @Override
    public List<Object> person(String text) {
        return List.of(Map.of("role", "user", "content", text));
    }

    @Override
    public List<Object> assistant(String text) {
        return List.of(Map.of("role", "assistant", "content", text));
    }

    @Override
    public List<Object> results(List<Outcome> outcomes) {
        // All results in one message: this is how the model learns that it can ask for several at once.
        return List.of(Map.of("role", "user", "content", outcomes.stream().map(outcome -> Map.of("type", "tool_result",
                "tool_use_id", outcome.callId(), "content", outcome.content(), "is_error", outcome.failed())).toList()));
    }

    @Override
    public List<Model> models(String url, String key) {
        try {
            var result = new ArrayList<Model>();
            for (var model : client(url, key).models().list().autoPager()) result.add(new Model(model.id(), model.displayName()));
            return result;
        } catch (AnthropicException failure) {
            throw failure(failure);
        }
    }

    private AnthropicClient client(String url, String key) {
        if (clients.size() > MAX_CLIENTS) clients.clear();
        return clients.computeIfAbsent(List.of(url, key), ignored -> AnthropicOkHttpClient.builder().baseUrl(url).apiKey(key)
                .timeout(Duration.ofMinutes(3)).maxRetries(1).build());
    }

    private static Failure failure(AnthropicException failure) {
        LoggerFactory.getLogger(AnthropicProvider.class).warn("Model provider ANTHROPIC failed: {}", failure instanceof AnthropicServiceException service
                ? "status=" + service.statusCode() + " type=" + service.type().map(Object::toString).orElse("") : failure.getClass().getSimpleName());
        return Failure.status(failure instanceof AnthropicServiceException service ? service.statusCode() : 503);
    }

    static long number(Map<String, Object> values, String name) {
        return values.get(name) instanceof Number number ? number.longValue() : 0;
    }
}
