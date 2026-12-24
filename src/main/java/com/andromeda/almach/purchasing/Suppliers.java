package com.andromeda.almach.purchasing;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Audit;
import com.andromeda.almach.shared.PageResponse;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import com.andromeda.almach.shared.WorkspaceRecords;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Suppliers of the workspace. Access follows the catalog permissions, since suppliers feed the catalog. */
@Service
@Transactional
public class Suppliers {
    static final String FEATURE = "SALES";
    static final List<String> COLUMNS = List.of("name", "trade_name", "document_type", "document_number",
            "state_registration", "email", "phone", "zip_code", "street", "number", "complement", "neighborhood",
            "city", "state", "notes");

    private final Scope scope;
    private final SqlStore store;
    private final WorkspaceRecords records;
    private final Audit audit;

    Suppliers(Scope scope, SqlStore store, WorkspaceRecords records, Audit audit) {
        this.scope = scope;
        this.store = store;
        this.records = records;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    PageResponse<Map<String, Object>> list(WorkspaceRecords.Filter filter) {
        return records.list(scope.workspace("catalog.read", FEATURE), filter, "suppliers", "r.*", "name", null);
    }

    @Transactional(readOnly = true)
    Map<String, Object> get(UUID id) {
        return records.find("suppliers", scope.workspace("catalog.read", FEATURE), id, false);
    }

    Map<String, Object> save(UUID id, SupplierInput input) {
        var context = scope.workspace("catalog.write", FEATURE);
        var row = save(context, id, input);
        audit.record(context, id == null ? "CREATE" : "UPDATE", "SUPPLIER", (UUID) row.get("id"));
        return row;
    }

    /** Creates or updates a supplier inside an existing workspace transaction (also used by the import). */
    Map<String, Object> save(Scope.Context context, UUID id, SupplierInput input) {
        List<Object> values = values(input);
        String document = (String) values.get(COLUMNS.indexOf("document_number"));
        if (document != null) {
            var other = store.row("select id from suppliers where tenant=? and workspace_id=? and document_number=?",
                    context.tenant(), context.workspaceId(), document);
            if (other != null && !other.get("id").equals(id)) {
                throw ApiError.conflict("Já existe um fornecedor com este documento.");
            }
        }
        if (id == null) {
            List<Object> pairs = new ArrayList<>();
            for (int index = 0; index < COLUMNS.size(); index++) {
                pairs.add(COLUMNS.get(index));
                pairs.add(values.get(index));
            }
            return store.insert("suppliers", context, pairs.toArray());
        }
        List<Object> args = new ArrayList<>(values);
        args.add(input.status());
        args.addAll(List.of(context.tenant(), context.workspaceId(), id));
        return store.require("update suppliers set " + String.join("=?,", COLUMNS)
                + "=?,status=coalesce(?,status),updated_at=now() where tenant=? and workspace_id=? and id=? returning *",
                args.toArray());
    }

    /** Finds a supplier by CPF/CNPJ digits, or null. */
    Map<String, Object> byDocument(Scope.Context context, String document) {
        return store.row("select * from suppliers where tenant=? and workspace_id=? and document_number=?",
                context.tenant(), context.workspaceId(), document(document));
    }

    private static List<Object> values(SupplierInput input) {
        if (CatalogFiscal.blank(input.name())) throw ApiError.invalid("Informe o nome do fornecedor.");
        String document = document(input.documentNumber());
        String type = CatalogFiscal.blank(input.documentType()) ? null : input.documentType();
        if (document != null) {
            if (type == null) type = document.length() == 14 ? "CNPJ" : document.length() == 11 ? "CPF" : null;
            if (!("CNPJ".equals(type) && document.matches("[0-9A-Z]{12}[0-9]{2}")
                    || "CPF".equals(type) && document.matches("[0-9]{11}"))) {
                throw ApiError.invalid("Documento do fornecedor inválido.");
            }
        }
        String state = text(input.state());
        if (state != null && !state.matches("[A-Za-z]{2}")) throw ApiError.invalid("UF deve ter 2 letras.");
        return new ArrayList<>(java.util.Arrays.asList(input.name().strip(), text(input.tradeName()), type, document,
                text(input.stateRegistration()), text(input.email()), text(input.phone()), text(input.zipCode()),
                text(input.street()), text(input.number()), text(input.complement()), text(input.neighborhood()),
                text(input.city()), state == null ? null : state.toUpperCase(java.util.Locale.ROOT), text(input.notes())));
    }

    /** CPF/CNPJ without punctuation. The first 12 characters of a CNPJ may be letters since July 2026. */
    private static String document(String value) {
        if (CatalogFiscal.blank(value)) return null;
        String document = value.replaceAll("[^0-9A-Za-z]", "").toUpperCase(java.util.Locale.ROOT);
        return document.isEmpty() ? null : document;
    }

    static String digits(String value) {
        if (CatalogFiscal.blank(value)) return null;
        String digits = value.replaceAll("\\D", "");
        return digits.isEmpty() ? null : digits;
    }

    private static String text(String value) {
        return CatalogFiscal.blank(value) ? null : value.strip();
    }
}
