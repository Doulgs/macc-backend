package com.andromeda.almach.dashboards;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Personal dashboard layouts. Each user keeps one layout per workspace and dashboard; the row is scoped by the
 * workspace context and by the authenticated user, both in the queries and in the RLS policy.
 */
@Service
@Transactional
class DashboardLayouts {
    static final int CONTRACT_VERSION = 1;
    private static final Pattern DASHBOARD_KEY = Pattern.compile("^[a-z0-9][a-z0-9-]{0,99}$");
    private static final Pattern WIDGET_ID = Pattern.compile("^[A-Za-z0-9:_-]{1,120}$");
    private static final Set<String> LAYOUT_KEYS = Set.of("columns", "widgets", "hidden", "shown");
    private static final Set<String> WIDGET_KEYS = Set.of("id", "x", "y", "w", "h");
    private static final int MAX_COLUMNS = 48;
    private static final int MAX_WIDGETS = 100;
    private static final int MAX_IDS = 200;
    private static final int MAX_POSITION = 10_000;
    private static final int MAX_HEIGHT = 200;
    private static final String OWNER = "tenant=? and tenant_owner=? and workspace_id=? and user_id=? and dashboard_key=?";

    private final Scope scope;
    private final SqlStore store;

    DashboardLayouts(Scope scope, SqlStore store) {
        this.scope = scope;
        this.store = store;
    }

    @Transactional(readOnly = true)
    Map<String, Object> get(String dashboardKey) {
        String key = key(dashboardKey);
        var context = scope.workspace(null, null);
        var row = store.row("select layout, version, updated_at from dashboard_layouts where " + OWNER,
                context.tenant(), context.owner(), context.workspaceId(), context.userId(), key);
        return response(key, row);
    }

    Map<String, Object> save(String dashboardKey, Object input) {
        String key = key(dashboardKey);
        Map<String, Object> layout = layout(input);
        var context = scope.workspace(null, null);
        var row = store.require("""
                insert into dashboard_layouts (tenant, tenant_owner, workspace_id, user_id, dashboard_key, layout, version)
                values (?, ?, ?, ?, ?, cast(? as jsonb), ?)
                on conflict (tenant, workspace_id, user_id, dashboard_key)
                do update set layout = excluded.layout, version = excluded.version, updated_at = now()
                returning layout, version, updated_at
                """, context.tenant(), context.owner(), context.workspaceId(), context.userId(), key,
                store.json(layout), CONTRACT_VERSION);
        return response(key, row);
    }

    void reset(String dashboardKey) {
        String key = key(dashboardKey);
        var context = scope.workspace(null, null);
        store.update("delete from dashboard_layouts where " + OWNER,
                context.tenant(), context.owner(), context.workspaceId(), context.userId(), key);
    }

    private static Map<String, Object> response(String key, Map<String, Object> row) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("dashboardKey", key);
        body.put("layout", row == null ? null : row.get("layout"));
        body.put("version", row == null ? CONTRACT_VERSION : row.get("version"));
        body.put("updatedAt", row == null ? null : row.get("updatedAt"));
        return body;
    }

    private static String key(String value) {
        if (value == null || !DASHBOARD_KEY.matcher(value).matches()) throw ApiError.missing();
        return value;
    }

    /** Validates the layout contract and returns a normalized copy, so only known fields are stored. */
    static Map<String, Object> layout(Object input) {
        if (!(input instanceof Map<?, ?> source)) throw ApiError.invalid("layout deve ser um objeto.");
        for (Object field : source.keySet()) {
            if (!LAYOUT_KEYS.contains(field)) throw ApiError.invalid("Campo de layout desconhecido: " + field + ".");
        }
        int columns = integer(source.get("columns"), "columns", 1, MAX_COLUMNS);
        if (!(source.get("widgets") instanceof List<?> widgets) || widgets.size() > MAX_WIDGETS) {
            throw ApiError.invalid("widgets deve ser uma lista com até " + MAX_WIDGETS + " itens.");
        }
        Set<String> seen = new HashSet<>();
        List<Map<String, Object>> normalized = new ArrayList<>();
        for (Object item : widgets) {
            if (!(item instanceof Map<?, ?> widget)) throw ApiError.invalid("Cada widget deve ser um objeto.");
            for (Object field : widget.keySet()) {
                if (!WIDGET_KEYS.contains(field)) throw ApiError.invalid("Campo de widget desconhecido: " + field + ".");
            }
            String id = widgetId(widget.get("id"));
            if (!seen.add(id)) throw ApiError.invalid("Widget duplicado: " + id + ".");
            int w = integer(widget.get("w"), "w", 1, columns);
            int x = integer(widget.get("x"), "x", 0, columns - w);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", id);
            entry.put("x", x);
            entry.put("y", integer(widget.get("y"), "y", 0, MAX_POSITION));
            entry.put("w", w);
            entry.put("h", integer(widget.get("h"), "h", 1, MAX_HEIGHT));
            normalized.add(entry);
        }
        Map<String, Object> layout = new LinkedHashMap<>();
        layout.put("columns", columns);
        layout.put("widgets", normalized);
        layout.put("hidden", ids(source.get("hidden"), "hidden"));
        layout.put("shown", ids(source.get("shown"), "shown"));
        return layout;
    }

    private static List<String> ids(Object value, String field) {
        if (value == null) return List.of();
        if (!(value instanceof List<?> items) || items.size() > MAX_IDS) {
            throw ApiError.invalid(field + " deve ser uma lista com até " + MAX_IDS + " itens.");
        }
        return items.stream().map(DashboardLayouts::widgetId).distinct().toList();
    }

    private static String widgetId(Object value) {
        if (!(value instanceof String id) || !WIDGET_ID.matcher(id).matches()) {
            throw ApiError.invalid("Identificador de widget inválido.");
        }
        return id;
    }

    private static int integer(Object value, String field, int min, int max) {
        if (!(value instanceof Integer || value instanceof Long || value instanceof Short)) {
            throw ApiError.invalid(field + " deve ser um número inteiro.");
        }
        long number = ((Number) value).longValue();
        if (number < min || number > max) throw ApiError.invalid(field + " deve estar entre " + min + " e " + max + ".");
        return (int) number;
    }
}
