package com.andromeda.almach.sales;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/catalog-items/{id}/image")
class CatalogImageController {
    private final CatalogImages images;

    CatalogImageController(CatalogImages images) {
        this.images = images;
    }

    @GetMapping
    Object get(@PathVariable UUID id) {
        return images.url(id);
    }

    @PutMapping
    Object put(@PathVariable UUID id, @RequestBody CatalogImages.Upload input) {
        return images.upload(id, input);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        images.remove(id);
    }
}
