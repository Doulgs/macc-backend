package com.andromeda.almach.assistant;

import org.springframework.stereotype.Component;

import java.util.*;

/** OpenAI, by the Responses API: the current models require it to use tools. Nothing is stored there. */
@Component
class OpenAiProvider implements ModelProvider {
    private final HttpModels http;

    OpenAiProvider(HttpModels http) {
        this.http = http;
    }

    @Override
    public Reply ask(Request request) {
        var tools = request.tools().stream().map(tool -> Map.of("type", "function", "name", tool.name(), "description", tool.description(),
                "parameters", tool.schema(), "strict", false)).toList();
        var answer = http.send(request.url() + "/responses", request.key(), Map.of("model", request.model(), "instructions", request.system(),
                "input", request.transcript(), "tools", tools, "store", false, "max_output_tokens", MAX_OUTPUT));
        var text = new StringBuilder();
        var calls = new ArrayList<Call>();
        var items = new ArrayList<Object>();
        for (var value : ToolCatalog.list(answer.get("output"))) {
            var item = ToolCatalog.map(value);
            // Without the encrypted content, a reasoning item refers to something that was not stored.
            if ("reasoning".equals(item.get("type")) && item.get("encrypted_content") == null) continue;
            items.add(item);
            if ("function_call".equals(item.get("type")))
                calls.add(new Call((String) item.get("call_id"), (String) item.get("name"), http.arguments(item.get("arguments"))));
            for (var part : ToolCatalog.list("message".equals(item.get("type")) ? item.get("content") : null)) {
                var piece = ToolCatalog.map(part);
                if ("output_text".equals(piece.get("type"))) text.append(piece.get("text"));
                if ("refusal".equals(piece.get("type"))) text.append(piece.get("refusal"));
            }
        }
        if ("incomplete".equals(answer.get("status"))) calls.clear();
        var usage = ToolCatalog.map(answer.get("usage"));
        return new Reply(text.toString(), calls, items, new Usage(AnthropicProvider.number(usage, "input_tokens"),
                AnthropicProvider.number(ToolCatalog.map(usage.get("input_tokens_details")), "cached_tokens"), 0, AnthropicProvider.number(usage, "output_tokens")));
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
        return outcomes.stream().<Object>map(outcome -> Map.of("type", "function_call_output", "call_id", outcome.callId(), "output", outcome.content())).toList();
    }

    @Override
    public List<Model> models(String url, String key) {
        return ToolCatalog.list(http.send(url + "/models", key, null).get("data")).stream().map(item -> (String) ToolCatalog.map(item).get("id"))
                .filter(id -> id.startsWith("gpt-") && !id.matches(".*(audio|realtime|image|transcribe|tts|search|instruct|3\\.5).*"))
                .sorted(Comparator.reverseOrder()).map(id -> new Model(id, id)).toList();
    }
}
