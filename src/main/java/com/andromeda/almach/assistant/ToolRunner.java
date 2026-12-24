package com.andromeda.almach.assistant;

import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;

/**
 * Runs an ability through the API of the application itself, with the access of the person who is talking. Permissions, plan, company
 * isolation, validation and audit are therefore the same as on the screens, and the model has no other way in.
 */
@Component
class ToolRunner {
    private static final int MAX_RESULT = 16_000;
    private static final int MAX_ROWS = 25;
    private static final Map<String, String> REFERENCES = Map.of("customerId", "/customers", "financialAccountId", "/financial-accounts",
            "sourceAccountId", "/financial-accounts", "destinationAccountId", "/financial-accounts", "catalogItemId", "/catalog-items",
            "supplierId", "/suppliers", "categoryId", "/financial-categories", "workspaceId", "/workspaces");
    private static final Map<String, String> LABELS = labels();
    private static final Set<String> MONEY = Set.of("amount", "originalAmount", "unitPrice", "unitCost", "basePrice", "costPrice", "initialBalance",
            "limitAmount", "discountAmount", "orderDiscount", "orderSurcharge", "freightAmount", "otherCharges", "total");
    private static final Map<String, String> VALUES = Map.ofEntries(Map.entry("INCOME", "Receita"), Map.entry("EXPENSE", "Despesa"),
            Map.entry("TRANSFER", "Transferência"), Map.entry("CONFIRMED", "Confirmado"), Map.entry("PENDING", "Pendente"), Map.entry("ACTIVE", "Ativo"),
            Map.entry("ARCHIVED", "Arquivado"), Map.entry("REVOKED", "Revogado"), Map.entry("OPEN", "Em aberto"), Map.entry("CLOSED", "Encerrado"),
            Map.entry("ADMIN", "Administrador"), Map.entry("FINANCE", "Financeiro"), Map.entry("SALES", "Vendas"), Map.entry("VIEWER", "Só leitura"),
            Map.entry("OWNER", "Proprietário"), Map.entry("PRODUCT", "Produto"), Map.entry("SERVICE", "Serviço"), Map.entry("INDIVIDUAL", "Pessoa física"),
            Map.entry("COMPANY", "Pessoa jurídica"), Map.entry("CASH", "Dinheiro"), Map.entry("BANK", "Conta bancária"), Map.entry("SAVINGS", "Poupança"),
            Map.entry("WALLET", "Carteira"), Map.entry("CREDIT", "Crédito"), Map.entry("INVESTMENT", "Investimento"), Map.entry("OTHER", "Outros"));
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json;
    private final String address;
    private volatile int port;

    ToolRunner(ObjectMapper json, @Value("${server.address:127.0.0.1}") String address) {
        this.json = json;
        this.address = address;
    }

    @EventListener
    void started(WebServerInitializedEvent event) {
        if (!"management".equals(event.getApplicationContext().getServerNamespace())) port = event.getWebServer().getPort();
    }

    /**
     * @param key identifies this call, so repeating it never creates a second record
     */
    Result run(ToolCatalog.Tool tool, Map<String, Object> input, Caller caller, String key) {
        var values = new LinkedHashMap<>(input);
        values.putAll(tool.fixed());
        String path = tool.path();
        for (String piece : tool.path().split("/")) {
            if (!piece.startsWith("{")) continue;
            Object value = values.get(piece.substring(1, piece.length() - 1));
            if (!(value instanceof String text) || !text.matches("[A-Za-z0-9_-]{1,64}")) return new Result(false, "Informe um " + piece + " válido.");
            path = path.replace(piece, text);
        }
        var uri = UriComponentsBuilder.newInstance().path(path);
        for (String name : tool.query()) {
            Object value = values.get(name);
            if (name.equals("size")) value = Math.clamp(value instanceof Number number ? number.intValue() : 15, 1, MAX_ROWS);
            if (value != null && !value.toString().isBlank()) uri.queryParam(name, "{" + name + "}").uriVariables(Map.of(name, value));
        }
        Object body = null;
        if (tool.open()) body = values.get("dados");
        else if (!tool.fields().isEmpty()) {
            var fields = new LinkedHashMap<String, Object>();
            tool.fields().forEach(name -> {
                if (values.get(name) != null) fields.put(name, values.get(name));
            });
            body = fields;
        }
        return call(tool.method(), uri.encode().build().toUriString(), body, caller, key);
    }

    /** What the person reads before approving. It comes from the stored data, not from what the model says about it. */
    Map<String, Object> describe(ToolCatalog.Tool tool, Map<String, Object> input, Caller caller) {
        var fields = new ArrayList<Map<String, Object>>();
        int target = tool.path().indexOf("/{id}");
        if (target > 0) fields.add(field("Registro", title(tool.path().substring(0, target), String.valueOf(input.get("id")), caller)));
        input.forEach((name, value) -> {
            if (name.equals("id") || name.equals("version") || value == null || value.toString().isBlank()) return;
            String shown = REFERENCES.containsKey(name) ? title(REFERENCES.get(name), value.toString(), caller) : text(name, value);
            fields.add(field(LABELS.getOrDefault(name, name), shown));
        });
        return Map.of("tool", tool.name(), "label", tool.label(), "fields", fields);
    }

    private String title(String collection, String id, Caller caller) {
        if (!id.matches("[0-9A-Fa-f-]{32,36}")) return id;
        var found = call("GET", collection + "/" + id, null, caller, null);
        var row = found.ok ? ToolCatalog.map(json.readValue(found.raw, Object.class)) : member(collection, id, caller);
        var parts = new ArrayList<String>();
        for (String name : List.of("saleNumber", "tradeName", "name", "legalName", "title", "description", "fullName", "email", "customerName", "contactName")) {
            if (row.get(name) instanceof String text && !text.isBlank() && !parts.contains(text) && parts.size() < 2) parts.add(text);
        }
        for (String name : List.of("total", "outstandingAmount", "amount")) {
            if (row.get(name) != null) {
                parts.add("R$ " + row.get(name).toString().replaceAll("(\\.\\d{2})\\d*$", "$1").replace('.', ','));
                break;
            }
        }
        return parts.isEmpty() ? "Código " + id : String.join(", ", parts);
    }

    private Map<String, Object> member(String collection, String id, Caller caller) {
        if (!collection.equals("/memberships")) return Map.of();
        var found = call("GET", "/memberships?size=100", null, caller, null);
        if (!found.ok) return Map.of();
        return ToolCatalog.list(ToolCatalog.map(json.readValue(found.raw, Object.class)).get("items")).stream().map(ToolCatalog::map)
                .filter(row -> id.equals(row.get("id"))).findFirst().orElse(Map.of());
    }

    private Result call(String method, String path, Object body, Caller caller, String key) {
        var request = HttpRequest.newBuilder(java.net.URI.create("http://" + address + ":" + port + "/api/v1" + path)).timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + caller.token).header("X-Workspace-Id", caller.workspace);
        caller.forward.forEach(request::header);
        if (key != null && !method.equals("GET")) request.header("Idempotency-Key", key);
        if (body != null) request.header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        try {
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            String text = response.body();
            if (response.statusCode() >= 300) return new Result(false, "Não foi possível: " + detail(text, response.statusCode()));
            if (text.isBlank()) return new Result(true, "Feito.");
            return new Result(true, text);
        } catch (IOException failure) {
            return new Result(false, "O sistema não respondeu. Confira se a ação aconteceu antes de repetir.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Result(false, "A ação foi interrompida.");
        }
    }

    private String detail(String text, int status) {
        try {
            var problem = ToolCatalog.map(json.readValue(text, Object.class));
            Object errors = problem.get("errors");
            return problem.getOrDefault("detail", "erro " + status) + (errors == null ? "" : " " + json.writeValueAsString(errors));
        } catch (RuntimeException unreadable) {
            return "erro " + status;
        }
    }

    /** Empty fields cost tokens and say nothing. */
    String compact(String text) {
        if (!text.startsWith("{") && !text.startsWith("[")) return text;
        String result = json.writeValueAsString(clean(json.readValue(text, Object.class)));
        return result.length() <= MAX_RESULT ? result
                : result.substring(0, MAX_RESULT) + "… [resultado cortado: use filtros ou peça outra página]";
    }

    private static Object clean(Object value) {
        if (value instanceof Map<?, ?> map) {
            var result = new LinkedHashMap<Object, Object>();
            map.forEach((key, item) -> {
                if (item == null || "".equals(item) || Set.of("tenant", "tenantOwner", "workspaceId", "imageKey").contains(key)) return;
                result.put(key, clean(item));
            });
            return result;
        }
        return value instanceof List<?> list ? list.stream().map(ToolRunner::clean).toList() : value;
    }

    private static Map<String, Object> field(String label, String value) {
        return Map.of("label", label, "value", value.length() > 600 ? value.substring(0, 600) + "…" : value);
    }

    /** Written the way people read it. A value that is not recognized appears exactly as it will be sent. */
    private static String text(String name, Object value) {
        if (value instanceof List<?> list) return String.join("\n", list.stream().map(item -> text(name, item)).toList());
        if (value instanceof Map<?, ?> map) {
            var parts = new ArrayList<String>();
            map.forEach((key, item) -> {
                if (item != null) parts.add(LABELS.getOrDefault(key.toString(), key.toString()) + ": " + text(key.toString(), item));
            });
            return String.join(", ", parts);
        }
        if (value instanceof Boolean flag) return flag ? "Sim" : "Não";
        String raw = value.toString();
        if (MONEY.contains(name) && raw.matches("-?\\d+(\\.\\d+)?"))
            return "R$ " + new java.text.DecimalFormat("#,##0.00##", java.text.DecimalFormatSymbols.getInstance(Locale.of("pt", "BR"))).format(new java.math.BigDecimal(raw));
        if (raw.matches("\\d{4}-\\d{2}-\\d{2}")) return raw.substring(8) + "/" + raw.substring(5, 7) + "/" + raw.substring(0, 4);
        return Set.of("text", "name", "description", "reason").contains(name) ? raw : VALUES.getOrDefault(raw, raw);
    }

    private static Map<String, String> labels() {
        String[] pairs = {"amount", "Valor", "originalAmount", "Valor", "description", "Descrição", "effectiveDate", "Data", "dueDate", "Vencimento",
                "paidAt", "Data do pagamento", "reason", "Motivo", "text", "Mensagem", "name", "Nome", "role", "Papel", "email", "E-mail", "status", "Situação",
                "type", "Tipo", "kind", "Tipo", "phone", "Telefone", "customerId", "Cliente", "financialAccountId", "Conta", "sourceAccountId", "Conta de origem",
                "destinationAccountId", "Conta de destino", "categoryId", "Categoria", "supplierId", "Fornecedor", "supplierName", "Fornecedor",
                "catalogItemId", "Produto", "quantity", "Quantidade", "unitPrice", "Preço unitário", "unitCost", "Custo unitário", "basePrice", "Preço",
                "costPrice", "Custo", "entryDate", "Data da entrada", "items", "Itens", "lines", "Linhas", "values", "Valores", "language", "Idioma",
                "installmentCount", "Parcelas", "firstDueDate", "Primeiro vencimento", "legalName", "Razão social", "tradeName", "Nome fantasia",
                "documentNumber", "Documento", "documentType", "Tipo de documento", "initialBalance", "Saldo inicial", "openingDate", "Data de abertura",
                "method", "Forma", "accounts", "Contas", "comment", "Comentário", "title", "Título", "date", "Data", "address", "Endereço", "replyTo", "Em resposta a",
                "orderDiscount", "Desconto", "discountAmount", "Desconto", "limitAmount", "Limite", "periodStart", "Início", "periodEnd", "Fim", "unit", "Unidade",
                "workspaceId", "Empresa", "section", "Seção", "dados", "Dados", "entryId", "Lote", "itemId", "Item"};
        var result = new HashMap<String, String>();
        for (int index = 0; index < pairs.length; index += 2) result.put(pairs[index], pairs[index + 1]);
        return Map.copyOf(result);
    }

    /** The person of the conversation. It exists only while the answer is prepared and is never stored. */
    record Caller(String token, String workspace, Map<String, String> forward) {
        @Override
        public String toString() {
            return "Caller";
        }
    }

    record Result(boolean ok, String raw) {
    }
}
