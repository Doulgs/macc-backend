package com.andromeda.almach.shared;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.*;

@Component
public class SqlStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public SqlStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public static BigDecimal decimal(Map<String, Object> row, String key) {
        return new BigDecimal(row.get(key).toString());
    }

    public List<Map<String, Object>> rows(String sql, Object... arguments) {
        return jdbc.query(sql, (result, index) -> map(result), bind(arguments));
    }

    public Map<String, Object> row(String sql, Object... arguments) {
        List<Map<String, Object>> results = rows(sql, arguments);
        return results.isEmpty() ? null : results.getFirst();
    }

    public Map<String, Object> require(String sql, Object... arguments) {
        Map<String, Object> result = row(sql, arguments);
        if (result == null) throw ApiError.missing();
        return result;
    }

    public <T> T scalar(String sql, Class<T> type, Object... arguments) {
        return jdbc.queryForObject(sql, type, bind(arguments));
    }

    public int update(String sql, Object... arguments) {
        return jdbc.update(sql, bind(arguments));
    }

    public Map<String, Object> insert(String table, Scope.Context context, Object... values) {
        return insert(table, context.tenant(), context.owner(), context.workspaceId(), values);
    }

    public Map<String, Object> insert(String table, UUID tenant, UUID owner, UUID workspace, Object... values) {
        List<String> columns = new ArrayList<>(List.of("tenant", "tenant_owner"));
        List<Object> parameters = new ArrayList<>(List.of(tenant, owner));
        if (workspace != null) {
            columns.add("workspace_id");
            parameters.add(workspace);
        }
        for (int index = 0; index < values.length; index += 2) {
            columns.add(identifier((String) values[index]));
            parameters.add(values[index + 1]);
        }
        String placeholders = String.join(", ", java.util.Collections.nCopies(columns.size(), "?"));
        return require("insert into " + identifier(table) + " (" + String.join(", ", columns) + ") values ("
                + placeholders + ") returning *", parameters.toArray());
    }

    public String json(Object value) {
        return json.writeValueAsString(value);
    }

    private Object[] bind(Object[] values) {
        return java.util.Arrays.stream(values).map(value -> value instanceof java.time.Instant time
                ? Timestamp.from(time) : value).toArray();
    }

    private Map<String, Object> map(ResultSet result) throws SQLException {
        var metadata = result.getMetaData();
        Map<String, Object> row = new LinkedHashMap<>();
        for (int index = 1; index <= metadata.getColumnCount(); index++) {
            Object value = result.getObject(index);
            if (value instanceof BigDecimal money) value = money.toPlainString();
            if (value instanceof Timestamp timestamp) value = timestamp.toInstant();
            if (value instanceof java.sql.Date date) value = date.toLocalDate();
            if (value != null && List.of("json", "jsonb").contains(metadata.getColumnTypeName(index))) {
                value = json.readValue(result.getString(index), Object.class);
            }
            row.put(camel(metadata.getColumnLabel(index)), value);
        }
        return row;
    }

    private String camel(String label) {
        String[] words = label.toLowerCase(Locale.ROOT).split("_");
        var name = new StringBuilder(words[0]);
        for (int index = 1; index < words.length; index++) {
            name.append(Character.toUpperCase(words[index].charAt(0))).append(words[index].substring(1));
        }
        return name.toString();
    }

    private String identifier(String name) {
        if (!name.matches("[a-z][a-z0-9_]*")) throw new IllegalArgumentException("Invalid SQL identifier");
        return name;
    }
}
