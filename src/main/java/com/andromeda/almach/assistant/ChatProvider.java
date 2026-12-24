package com.andromeda.almach.assistant;

import org.springframework.stereotype.Component;

import java.util.*;

/** Gemini, DeepSeek and OpenRouter, which share the chat completions format. */
@Component
class ChatProvider implements ModelProvider {
    private final HttpModels http;

    ChatProvider(HttpModels http) {
        this.http = http;
    }

    @Override
    public Reply ask(Request request) {
        var messages = new ArrayList<Object>(List.of(Map.of("role", "system", "content", request.system())));
        messages.addAll(request.transcript());
        var body = new LinkedHashMap<String, Object>(Map.of("model", request.model(), "messages", messages, "max_tokens", MAX_OUTPUT,
                "tools", request.tools().stream().map(tool -> Map.of("type", "function", "function",
                        Map.of("name", tool.name(), "description", tool.description(), "parameters", tool.schema()))).toList()));
        // DeepSeek requires its whole reasoning of earlier turns, which is not kept.
        if (request.model().startsWith("deepseek-")) body.put("thinking", Map.of("type", "disabled"));
        var answer = http.send(request.url() + "/chat/completions", request.key(), body);
        var choices = ToolCatalog.list(answer.get("choices"));
        if (choices.isEmpty()) throw Failure.status(503);
        var choice = ToolCatalog.map(choices.getFirst());
        var message = ToolCatalog.map(choice.get("message"));
        var calls = new ArrayList<Call>();
        for (var item : ToolCatalog.list(message.get("tool_calls"))) {
            var call = ToolCatalog.map(item);
            var function = ToolCatalog.map(call.get("function"));
            calls.add(new Call((String) call.get("id"), (String) function.get("name"), http.arguments(function.get("arguments"))));
        }
        if ("length".equals(choice.get("finish_reason"))) calls.clear();
        var usage = ToolCatalog.map(answer.get("usage"));
        long cached = Math.max(AnthropicProvider.number(ToolCatalog.map(usage.get("prompt_tokens_details")), "cached_tokens"),
                AnthropicProvider.number(usage, "prompt_cache_hit_tokens"));
        // Gemini counts its reasoning only in the total.
        long output = Math.max(AnthropicProvider.number(usage, "completion_tokens"),
                AnthropicProvider.number(usage, "total_tokens") - AnthropicProvider.number(usage, "prompt_tokens"));
        return new Reply(message.get("content") instanceof String text ? text : "", calls, List.of(message),
                new Usage(AnthropicProvider.number(usage, "prompt_tokens"), cached, 0, output));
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
        return outcomes.stream().<Object>map(outcome -> Map.of("role", "tool", "tool_call_id", outcome.callId(), "content", outcome.content())).toList();
    }

    @Override
    public List<Model> models(String url, String key) {
        // The list of OpenRouter is public, so the key is checked apart.
        if (url.contains("openrouter")) http.send(url + "/key", key, null);
        return ToolCatalog.list(http.send(url + "/models", key, null).get("data")).stream().map(ToolCatalog::map)
                .filter(model -> !model.containsKey("supported_parameters") || ToolCatalog.list(model.get("supported_parameters")).contains("tools"))
                .map(model -> new Model(((String) model.get("id")).replaceFirst("^models/", ""), (String) model.getOrDefault("name", model.get("id"))))
                .filter(model -> !model.id().matches(".*(embedding|image|tts|live|audio|imagen|veo|aqa).*"))
                .map(model -> new Model(model.id(), model.name().replaceFirst("^models/", ""))).limit(400).toList();
    }
}
