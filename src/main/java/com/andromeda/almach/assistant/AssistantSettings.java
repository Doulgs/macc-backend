package com.andromeda.almach.assistant;

import com.andromeda.almach.shared.*;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

/** Which model answers in each company, with the key of the platform or with a key of the company. */
@Component
class AssistantSettings {
    static final String FEATURE = "ASSISTANT";
    private static final String MANAGE = "workspaces.manage";
    private final SqlStore store;
    private final Scope scope;
    private final Audit audit;
    private final SecretBox secrets;
    private final TransactionTemplate transaction;
    private final Map<Provider, ModelProvider> dialects = new EnumMap<>(Provider.class);
    private final Map<Provider, String> urls = new EnumMap<>(Provider.class);
    private final Map<Provider, String> keys = new EnumMap<>(Provider.class);
    private final String defaultModel;

    AssistantSettings(SqlStore store, Scope scope, Audit audit, SecretBox secrets, TransactionTemplate transaction, Environment environment,
                      AnthropicProvider anthropic, OpenAiProvider openAi, ChatProvider chat) {
        this.store = store;
        this.scope = scope;
        this.audit = audit;
        this.secrets = secrets;
        this.transaction = transaction;
        defaultModel = environment.getRequiredProperty("almach.assistant.default-model");
        for (var provider : Provider.values()) {
            String name = provider.name().toLowerCase(Locale.ROOT);
            dialects.put(provider, provider == Provider.ANTHROPIC ? anthropic : provider == Provider.OPENAI ? openAi : chat);
            urls.put(provider, environment.getRequiredProperty("almach.assistant.urls." + name));
            keys.put(provider, environment.getProperty("almach.assistant.keys." + name, ""));
        }
    }

    /** The model in use, or null when there is none to use. Runs inside the transaction of the caller. */
    Choice choice(Scope.Context context) {
        var row = store.row("select provider,model,own_key,instructions from assistant_settings where tenant=? and workspace_id=?",
                context.tenant(), context.workspaceId());
        var offered = offered();
        if (row != null) {
            var provider = Provider.of((String) row.get("provider"));
            boolean own = Boolean.TRUE.equals(row.get("ownKey"));
            String model = (String) row.get("model");
            String instructions = (String) row.get("instructions");
            if (own && credential(context, provider) != null) return new Choice(provider, model, true, instructions);
            if (!own && offered.stream().anyMatch(item -> provider.name().equals(item.get("provider")) && model.equals(item.get("model"))))
                return new Choice(provider, model, false, instructions);
            return fallback(offered, instructions);
        }
        return fallback(offered, "");
    }

    private Choice fallback(List<Map<String, Object>> offered, String instructions) {
        return offered.stream().min(Comparator.comparing(item -> !defaultModel.equals(item.get("model"))))
                .map(item -> new Choice(Provider.of((String) item.get("provider")), (String) item.get("model"), false, instructions)).orElse(null);
    }

    ModelProvider dialect(Provider provider) {
        return dialects.get(provider);
    }

    String url(Provider provider) {
        return urls.get(provider);
    }

    /** Runs inside the transaction of the caller. */
    String key(Scope.Context context, Provider provider, boolean own) {
        if (!own) return keys.get(provider);
        var row = credential(context, provider);
        if (row == null) throw new ModelProvider.Failure("A chave do provedor foi removida. Escolha outro modelo em Configurações, Hour.IA.");
        return secrets.open((String) row.get("apiKey"), owner(context, provider));
    }

    Map<String, Object> read() {
        return transaction.execute(status -> view(scope.workspace(MANAGE, FEATURE)));
    }

    Map<String, Object> save(AssistantController.SettingsInput input) {
        var provider = Provider.of(input.provider());
        return transaction.execute(status -> {
            var context = scope.workspace(MANAGE, FEATURE);
            if (input.ownKey() && credential(context, provider) == null) throw ApiError.invalid("Conecte a chave deste provedor antes de usar.");
            if (!input.ownKey() && offered().stream().noneMatch(item -> provider.name().equals(item.get("provider")) && input.model().equals(item.get("model"))))
                throw ApiError.invalid("Este modelo não está disponível nos créditos do plano.");
            store.update("""
                    insert into assistant_settings (tenant,tenant_owner,workspace_id,provider,model,own_key,instructions) values (?,?,?,?,?,?,?)
                    on conflict (workspace_id) do update set provider=excluded.provider,model=excluded.model,own_key=excluded.own_key,
                        instructions=excluded.instructions,updated_at=now()
                    """, context.tenant(), context.owner(), context.workspaceId(), provider.name(), input.model(), input.ownKey(),
                    input.instructions() == null ? "" : input.instructions().strip());
            audit.record(context, "UPDATE", "ASSISTANT_SETTINGS", context.workspaceId());
            return view(context);
        });
    }

    /** The key is tested before it is stored, and never leaves the server again. */
    Map<String, Object> connect(String name, String key) {
        var provider = Provider.of(name);
        var context = manager();
        if (!secrets.enabled()) throw ApiError.invalid("O servidor ainda não foi configurado para guardar chaves.");
        String value = key.strip();
        try {
            dialects.get(provider).models(urls.get(provider), value);
        } catch (ModelProvider.Failure failure) {
            throw ApiError.invalid(failure.getMessage());
        }
        return transaction.execute(status -> {
            var current = scope.workspace(MANAGE, FEATURE);
            store.update("""
                    insert into assistant_credentials (tenant,tenant_owner,workspace_id,provider,api_key,key_hint) values (?,?,?,?,?,?)
                    on conflict (workspace_id,provider) do update set api_key=excluded.api_key,key_hint=excluded.key_hint,updated_at=now()
                    """, current.tenant(), current.owner(), current.workspaceId(), provider.name(), secrets.seal(value, owner(context, provider)),
                    value.substring(Math.max(0, value.length() - 4)));
            audit.record(current, "CONNECT", "ASSISTANT_PROVIDER", current.workspaceId());
            return view(current);
        });
    }

    void disconnect(String name) {
        var provider = Provider.of(name);
        transaction.executeWithoutResult(status -> {
            var context = scope.workspace(MANAGE, FEATURE);
            store.update("delete from assistant_credentials where tenant=? and workspace_id=? and provider=?", context.tenant(), context.workspaceId(), provider.name());
            audit.record(context, "DISCONNECT", "ASSISTANT_PROVIDER", context.workspaceId());
        });
    }

    List<ModelProvider.Model> models(String name) {
        var provider = Provider.of(name);
        String key = transaction.execute(status -> {
            var context = scope.workspace(MANAGE, FEATURE);
            if (credential(context, provider) == null) throw ApiError.missing();
            return key(context, provider, true);
        });
        try {
            return dialects.get(provider).models(urls.get(provider), key);
        } catch (ModelProvider.Failure failure) {
            throw ApiError.invalid(failure.getMessage());
        }
    }

    private Scope.Context manager() {
        return transaction.execute(status -> scope.workspace(MANAGE, FEATURE));
    }

    private Map<String, Object> view(Scope.Context context) {
        var choice = choice(context);
        var hints = new HashMap<Object, Object>();
        store.rows("select provider,key_hint from assistant_credentials where tenant=? and workspace_id=?", context.tenant(), context.workspaceId())
                .forEach(row -> hints.put(row.get("provider"), row.get("keyHint")));
        var result = new LinkedHashMap<String, Object>();
        result.put("provider", choice == null ? null : choice.provider.name());
        result.put("model", choice == null ? null : choice.model);
        result.put("ownKey", choice != null && choice.ownKey);
        result.put("instructions", choice == null ? "" : choice.instructions);
        result.put("providers", Arrays.stream(Provider.values()).map(provider -> {
            var item = new LinkedHashMap<String, Object>();
            item.put("id", provider.name());
            item.put("name", provider.label);
            item.put("connected", hints.containsKey(provider.name()));
            item.put("keyHint", hints.get(provider.name()));
            return item;
        }).toList());
        result.put("models", offered());
        return result;
    }

    /** Models that the platform pays for, covered by the credits of the plan. */
    private List<Map<String, Object>> offered() {
        return store.rows("select provider,model,name from ai_models where status='ACTIVE' order by position").stream()
                .filter(row -> !keys.get(Provider.of((String) row.get("provider"))).isBlank()).toList();
    }

    private Map<String, Object> credential(Scope.Context context, Provider provider) {
        return store.row("select api_key from assistant_credentials where tenant=? and workspace_id=? and provider=?",
                context.tenant(), context.workspaceId(), provider.name());
    }

    private static String owner(Scope.Context context, Provider provider) {
        return "assistant:" + context.workspaceId() + ":" + provider;
    }

    record Choice(Provider provider, String model, boolean ownKey, String instructions) {
    }
}
