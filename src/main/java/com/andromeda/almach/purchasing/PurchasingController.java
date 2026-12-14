package com.andromeda.almach.purchasing;

import com.andromeda.almach.shared.WorkspaceRecords.Filter;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
class PurchasingController {
    private final Suppliers suppliers;
    private final CatalogImports imports;

    PurchasingController(Suppliers suppliers, CatalogImports imports) {
        this.suppliers = suppliers;
        this.imports = imports;
    }

    @GetMapping("/suppliers")
    Object list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                @RequestParam(required = false) String q, @RequestParam(required = false) String status,
                @RequestParam(required = false) String sort) {
        return suppliers.list(new Filter(page, size, q, status, null, null, sort, null, null, null, null));
    }

    @GetMapping("/suppliers/{id}")
    Object get(@PathVariable UUID id) {
        return suppliers.get(id);
    }

    @PostMapping("/suppliers")
    @ResponseStatus(HttpStatus.CREATED)
    Object create(@Valid @RequestBody SupplierInput input) {
        return suppliers.save(null, input);
    }

    @PatchMapping("/suppliers/{id}")
    Object update(@PathVariable UUID id, @Valid @RequestBody SupplierInput input) {
        return suppliers.save(id, input);
    }

    @PostMapping("/catalog-items/import/preview")
    Map<String, Object> preview(@Valid @RequestBody CatalogImports.Request input) {
        return imports.preview(input);
    }

    @PostMapping("/catalog-items/import")
    Map<String, Object> importItems(@Valid @RequestBody CatalogImports.Request input,
                                    @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return imports.run(input, key);
    }
}
