package com.andromeda.almach.assistant;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.*;

/**
 * Every ability of the assistant is one operation of the public API. The file tools.json chooses the operations and explains them;
 * the fields come from the API contract, so an ability cannot drift from what the screens use.
 */
@Component
class ToolCatalog {
    private static final Set<String> KEPT = Set.of("type", "enum", "description", "minimum", "maximum", "minItems", "maxItems", "maxLength", "format");
    private static final int DEPTH = 6;
    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final Map<String, Object> contract;

    ToolCatalog(ObjectMapper json) throws IOException {
        var options = new LoaderOptions();
        options.setCodePointLimit(20_000_000);
        options.setMaxAliasesForCollections(1_000);
        try (var yaml = new ClassPathResource("assistant/openapi.yaml").getInputStream();
             var list = new ClassPathResource("assistant/tools.json").getInputStream()) {
            contract = new Yaml(new SafeConstructor(options)).load(yaml);
            for (var entry : json.readValue(list, Object[].class)) {
                var tool = tool(map(entry));
                if (tools.put(tool.name, tool) != null) throw new IllegalStateException("Repeated tool " + tool.name);
            }
        }
    }

    /** Always in the same order, which lets the provider reuse its cache. */
    List<Tool> allowed(Set<String> permissions, Set<String> features) {
        return tools.values().stream().filter(tool -> (tool.permission == null || permissions.contains(tool.permission))
                && (tool.feature == null || features.contains(tool.feature))).toList();
    }

    Tool find(String name) {
        return tools.get(name);
    }

    int size() {
        return tools.size();
    }

    private Tool tool(Map<String, Object> entry) {
        String name = (String) entry.get("name");
        String[] operation = ((String) entry.get("operation")).split(" ");
        var path = map(map(contract.get("paths")).get("/api/v1" + operation[1]));
        var definition = map(path.get(operation[0].toLowerCase(Locale.ROOT)));
        if (definition.isEmpty()) throw new IllegalStateException("Operation not in the contract: " + entry.get("operation"));
        var fixed = map(entry.get("fixed"));
        var values = map(entry.get("values"));
        var properties = new LinkedHashMap<String, Object>();
        var required = new ArrayList<Object>();
        var query = new ArrayList<String>();
        var parameters = new ArrayList<>(list(path.get("parameters")));
        parameters.addAll(list(definition.get("parameters")));
        for (var item : parameters) {
            var parameter = resolve(map(item));
            String key = (String) parameter.get("name");
            boolean inPath = "path".equals(parameter.get("in"));
            if (!inPath && !"query".equals(parameter.get("in")) || fixed.containsKey(key)) continue;
            var schema = schema(map(parameter.get("schema")), DEPTH);
            if (values.containsKey(key)) schema.put("enum", values.get(key));
            properties.put(key, schema);
            if (inPath) required.add(key);
            else query.add(key);
        }
        // Path parameters that the contract forgot to declare.
        for (var piece : operation[1].split("/")) {
            if (!piece.startsWith("{")) continue;
            String key = piece.substring(1, piece.length() - 1);
            if (fixed.containsKey(key) || properties.containsKey(key)) continue;
            properties.put(key, new LinkedHashMap<>(Map.of("type", "string")));
            required.add(key);
        }
        var body = map(map(map(map(definition.get("requestBody")).get("content")).get("application/json")).get("schema"));
        var fields = new LinkedHashSet<String>();
        boolean open = false;
        if (!body.isEmpty()) {
            var input = resolve(body);
            for (var field : map(input.get("properties")).entrySet()) {
                // The company comes from the conversation, never from the model.
                if (field.getKey().equals("workspaceId") && !operation[1].equals("/invitations")) continue;
                fields.add(field.getKey());
                properties.put(field.getKey(), schema(map(field.getValue()), DEPTH));
            }
            for (var field : list(input.get("required"))) if (fields.contains((String) field) && !required.contains(field)) required.add(field);
            open = fields.isEmpty();
            if (open) {
                fields.add("dados");
                properties.put("dados", new LinkedHashMap<>(Map.of("type", "object", "description", "Campos da seção, com os mesmos nomes vistos na consulta.")));
                required.add("dados");
            }
        }
        var schema = new LinkedHashMap<String, Object>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        return new Tool(name, (String) entry.get("label"), (String) entry.get("description"), (String) entry.get("permission"),
                (String) entry.get("feature"), Boolean.TRUE.equals(entry.get("confirm")), operation[0], operation[1], fixed,
                List.copyOf(query), Collections.unmodifiableSet(fields), open, schema);
    }

    /** Only what every provider accepts in a tool schema. */
    private Map<String, Object> schema(Map<String, Object> source, int depth) {
        var input = resolve(source);
        var result = new LinkedHashMap<String, Object>();
        input.forEach((key, value) -> {
            if (KEPT.contains(key) && !(key.equals("format") && !"date".equals(value))) result.put(key, value);
        });
        result.putIfAbsent("type", input.containsKey("properties") ? "object" : "string");
        if (depth == 0) return result;
        if (input.containsKey("properties")) {
            var properties = new LinkedHashMap<String, Object>();
            map(input.get("properties")).forEach((key, value) -> properties.put(key, schema(map(value), depth - 1)));
            result.put("properties", properties);
            if (input.containsKey("required")) result.put("required", input.get("required"));
        }
        if ("array".equals(result.get("type"))) result.put("items", schema(map(input.get("items")), depth - 1));
        return result;
    }

    private Map<String, Object> resolve(Map<String, Object> value) {
        var current = value;
        while (current.get("$ref") instanceof String reference) {
            Object target = contract;
            for (String piece : reference.substring(2).split("/")) target = map(target).get(piece);
            current = map(target);
        }
        return current;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    @SuppressWarnings("unchecked")
    static List<Object> list(Object value) {
        return value instanceof List<?> list ? (List<Object>) list : List.of();
    }

    /**
     * @param confirm the person approves it before it runs: it moves money, talks to someone outside, or changes what already exists
     * @param open    the body has no fixed fields, so the model sends it in "dados"
     */
    record Tool(String name, String label, String description, String permission, String feature, boolean confirm, String method,
                String path, Map<String, Object> fixed, List<String> query, Set<String> fields, boolean open, Map<String, Object> schema) {
        boolean reads() {
            return method.equals("GET");
        }
    }
}
