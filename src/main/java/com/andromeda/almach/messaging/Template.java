package com.andromeda.almach.messaging;

import com.andromeda.almach.shared.ApiError;
import tools.jackson.databind.JsonNode;

import java.util.*;
import java.util.regex.Pattern;

/** Approved message model. Only models made of text are offered: the others need files or links that the chat does not ask for. */
record Template(String name, String language, String category, String header, String body, String footer, List<String> buttons,
                List<Field> fields) {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([A-Za-z0-9_]{1,64})\\s*}}");

    static Template read(JsonNode item) {
        String category = WhatsAppGateway.text(item, "category");
        if (category == null || category.equals("AUTHENTICATION")) return null;
        String header = null;
        String body = null;
        String footer = null;
        var buttons = new ArrayList<String>();
        for (JsonNode component : item.path("components")) {
            String text = WhatsAppGateway.text(component, "text");
            switch (Objects.requireNonNullElse(WhatsAppGateway.text(component, "type"), "")) {
                case "HEADER" -> {
                    if (!"TEXT".equals(WhatsAppGateway.text(component, "format"))) return null;
                    header = text;
                }
                case "BODY" -> body = text;
                case "FOOTER" -> footer = text;
                case "BUTTONS" -> {
                    for (JsonNode button : component.path("buttons")) {
                        String url = WhatsAppGateway.text(button, "url");
                        String type = WhatsAppGateway.text(button, "type");
                        if (!Set.of("QUICK_REPLY", "URL", "PHONE_NUMBER").contains(String.valueOf(type)) || url != null && url.contains("{{")) return null;
                        buttons.add(Objects.requireNonNullElse(WhatsAppGateway.text(button, "text"), ""));
                    }
                }
                default -> {
                    return null;
                }
            }
        }
        if (body == null) return null;
        var fields = new ArrayList<Field>();
        collect(fields, "HEADER", header);
        collect(fields, "BODY", body);
        return new Template(WhatsAppGateway.text(item, "name"), WhatsAppGateway.text(item, "language"), category, header, body, footer, buttons, fields);
    }

    private static void collect(List<Field> fields, String part, String text) {
        if (text == null) return;
        var matcher = PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            var field = new Field(part, matcher.group(1));
            if (!fields.contains(field)) fields.add(field);
        }
    }

    /** Body of the request to Meta. Values follow the order of the fields. */
    Map<String, Object> payload(List<String> values) {
        if (values.size() != fields.size()) throw ApiError.bad("Preencha todos os campos do modelo.");
        var components = new ArrayList<Map<String, Object>>();
        for (String part : List.of("HEADER", "BODY")) {
            var parameters = new ArrayList<Map<String, Object>>();
            for (int index = 0; index < fields.size(); index++) {
                if (!fields.get(index).part().equals(part)) continue;
                String value = values.get(index) == null ? "" : values.get(index).strip();
                // Meta refuses line breaks and long runs of spaces inside a field.
                if (value.isEmpty() || value.length() > 600) throw ApiError.bad("Preencha todos os campos do modelo, com até 600 caracteres.");
                var parameter = new LinkedHashMap<String, Object>();
                parameter.put("type", "text");
                if (!fields.get(index).name().matches("[0-9]+")) parameter.put("parameter_name", fields.get(index).name());
                parameter.put("text", value.replaceAll("\\s+", " "));
                parameters.add(parameter);
            }
            if (!parameters.isEmpty()) components.add(Map.of("type", part.toLowerCase(Locale.ROOT), "parameters", parameters));
        }
        return Map.of("name", name, "language", Map.of("code", language), "components", components);
    }

    /** What the customer reads, kept in the history. */
    String render(List<String> values) {
        var text = new StringBuilder();
        if (header != null) text.append(fill("HEADER", header, values)).append("\n\n");
        text.append(fill("BODY", body, values));
        if (footer != null) text.append("\n\n").append(footer);
        return text.toString();
    }

    private String fill(String part, String text, List<String> values) {
        return PLACEHOLDER.matcher(text).replaceAll(match ->
                java.util.regex.Matcher.quoteReplacement(values.get(fields.indexOf(new Field(part, match.group(1)))).strip()));
    }

    record Field(String part, String name) {
    }
}
