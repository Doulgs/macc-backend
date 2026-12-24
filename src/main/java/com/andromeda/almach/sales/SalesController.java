package com.andromeda.almach.sales;

import com.andromeda.almach.purchasing.CatalogFiscal;
import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.WorkspaceRecords.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.HandlerMapping;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
class SalesController {
    private final SalesService sales;
    private final CatalogStock stock;

    private final CustomerProfiles profiles;

    SalesController(SalesService sales, CustomerProfiles profiles, CatalogStock stock) {
        this.stock = stock;
        this.sales = sales;
        this.profiles = profiles;
    }

    @GetMapping({"/customers", "/catalog-items", "/sales"})
    Object list(HttpServletRequest request, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                @RequestParam(required = false) String q, @RequestParam(required = false) String status,
                @RequestParam(required = false) LocalDate startDate, @RequestParam(required = false) LocalDate endDate,
                @RequestParam(required = false) String sort, @RequestParam(required = false) String kind) {
        return sales.list(resource(request), new Filter(page, size, q, status, startDate, endDate, sort, null, null, null, kind));
    }

    @GetMapping("/customers/default-consumer")
    Object defaultConsumer() {
        return sales.defaultConsumer();
    }

    @GetMapping({"/customers/{id}", "/catalog-items/{id}", "/sales/{id}"})
    Object get(HttpServletRequest request, @PathVariable UUID id) {
        return sales.get(resource(request), id);
    }

    @PostMapping("/customers")
    @ResponseStatus(HttpStatus.CREATED)
    Object customer(@Valid @RequestBody Customer input) {
        return sales.customer(null, input);
    }

    @PatchMapping("/customers/{id}")
    Object patchCustomer(@PathVariable UUID id, @Valid @RequestBody Customer input) {
        return sales.customer(id, input);
    }

    @PostMapping("/customers/registration")
    @ResponseStatus(HttpStatus.CREATED)
    Object createRegistration(@Valid @RequestBody CustomerRegistration input,
                              @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return sales.createRegistration(input, key);
    }

    @PatchMapping("/customers/{id}/registration")
    Object updateRegistration(@PathVariable UUID id, @Valid @RequestBody CustomerRegistration input,
                              @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return sales.updateRegistration(id, input, key);
    }

    record CustomerRegistration(@NotNull Map<String, Object> profile,
                                @NotNull @Size(max = 100) List<@NotNull @Valid RegistrationItem> addresses,
                                @Size(max = 100) List<@NotNull @Valid RegistrationItem> contacts) {
        CustomerRegistration {
            if (contacts == null) contacts = List.of();
        }
    }

    record RegistrationItem(UUID id, @NotNull Map<String, Object> fields) {}

    @PatchMapping("/customers/{id}/profile/{section}")
    Object updateProfile(@PathVariable UUID id, @PathVariable String section,
                         @RequestBody Map<String, Object> input) {
        if (!List.of("profile", "financial").contains(section)) throw ApiError.missing();
        return profiles.save(id, section, null, input);
    }

    @PostMapping("/customers/{id}/profile/{section}")
    @ResponseStatus(HttpStatus.CREATED)
    Object addProfileItem(@PathVariable UUID id, @PathVariable String section,
                          @RequestBody Map<String, Object> input) {
        if (List.of("profile", "financial").contains(section)) throw ApiError.missing();
        return profiles.save(id, section, null, input);
    }

    @PatchMapping("/customers/{id}/profile/{section}/{itemId}")
    Object updateProfileItem(@PathVariable UUID id, @PathVariable String section, @PathVariable UUID itemId,
                             @RequestBody Map<String, Object> input) {
        if (List.of("profile", "financial").contains(section)) throw ApiError.missing();
        return profiles.save(id, section, itemId, input);
    }

    @GetMapping("/catalog-items/units")
    List<Map<String, String>> catalogUnits() {
        return sales.catalogUnits();
    }

    @GetMapping("/catalog-items/{id}/stock")
    Object stock(@PathVariable UUID id, @RequestParam(defaultValue = "0") int page,
                 @RequestParam(defaultValue = "10") int size) {
        return stock.list(id, page, size);
    }

    @GetMapping("/catalog-items/{id}/history")
    Object catalogHistory(@PathVariable UUID id, @RequestParam(defaultValue = "0") int page) {
        return stock.history(id, page);
    }

    @PostMapping("/catalog-items/{id}/stock")
    @ResponseStatus(HttpStatus.CREATED)
    Object receiveStock(@PathVariable UUID id, @Valid @RequestBody CatalogStock.Receipt input,
                        @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return stock.receive(id, input, key);
    }

    @PatchMapping("/catalog-items/{id}/stock/{entryId}")
    Object updateStockEntry(@PathVariable UUID id, @PathVariable UUID entryId,
                            @Valid @RequestBody CatalogStock.Receipt input) {
        return stock.updateEntry(id, entryId, input);
    }

    @DeleteMapping("/catalog-items/{id}/stock/{entryId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteStockEntry(@PathVariable UUID id, @PathVariable UUID entryId) {
        stock.deleteEntry(id, entryId);
    }

    @PostMapping("/catalog-items")
    @ResponseStatus(HttpStatus.CREATED)
    Object catalog(@Valid @RequestBody Catalog input) {
        return sales.catalog(null, input);
    }

    @PatchMapping("/catalog-items/{id}")
    Object patchCatalog(@PathVariable UUID id, @Valid @RequestBody Catalog input) {
        return sales.catalog(id, input);
    }

    @PatchMapping("/catalog-items/{id}/status")
    Object patchProductStatus(@PathVariable UUID id, @Valid @RequestBody ProductStatus input) {
        return sales.setProductStatus(id, input.status());
    }

    record ProductStatus(@NotBlank @Pattern(regexp = "ACTIVE|ARCHIVED") String status) {}

    @PostMapping("/sales")
    @ResponseStatus(HttpStatus.CREATED)
    Object create(@Valid @RequestBody Sale input,
                  @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return sales.createSale(input, key);
    }

    @PatchMapping("/sales/{id}")
    Object patch(@PathVariable UUID id, @Valid @RequestBody Sale input) {
        return sales.sale(id, input);
    }

    @PostMapping("/sales/{id}/{action:confirm|cancel}")
    Object command(@PathVariable UUID id, @PathVariable String action, @Valid @RequestBody(required = false) Command input,
                   @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return sales.command(id, action, input, key);
    }

    private String resource(HttpServletRequest request) {
        String pattern = (String) request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern.substring("/api/v1/".length()).split("/", 2)[0];
    }

    record Customer(@NotBlank @Size(max = 160) String name, @Pattern(regexp = "CPF|CNPJ") String documentType,
                    @Size(max = 32) String documentNumber,
                    @Email @Size(max = 254) String email, @Size(max = 40) String phone, @Size(max = 500) String address,
                    @Pattern(regexp = "ACTIVE|ARCHIVED") String status, UUID workspaceId,
                    @Pattern(regexp = "INDIVIDUAL|COMPANY") String personType) {
    }

    record Catalog(@NotBlank @Size(max = 160) String name, @NotBlank @Pattern(regexp = "PRODUCT|SERVICE") String kind,
                   @Size(max = 60) String sku, @Size(max = 24) String unit, @NotBlank String basePrice,
                   @Pattern(regexp = "BRL") String currency, @Pattern(regexp = "ACTIVE|ARCHIVED") String status,
                   UUID workspaceId, @Size(max = 64) @Pattern(regexp = "[a-z0-9]+(-[a-z0-9]+)*|^$") String icon,
                   @Pattern(regexp = "#[0-9A-Fa-f]{6}|^$") String color,
                   String costPrice, String marginPercent, String barcode, String ncm, String cest, String cfop,
                   String origin, String icmsRate, String ipiRate, String pisRate, String cofinsRate, String issRate,
                   UUID supplierId, @Size(max = 60) String supplierCode,
                   @Size(max = 160) String complement, @Size(max = 40) String packaging, String grossWeight,
                   String netWeight, String volumeFactor, @Size(max = 60) String originalCode,
                   @Size(max = 60) String manufacturerCode, String commissionPercent, String freightAmount,
                   String supplierPrice, String supplierPriceDate, String costPriceDate, String costFactor,
                   String costFactorDate, String discountPercent, String discountAmount, String icmsCst,
                   String icmsBaseReduction, String ipiCst, String ipiFrameworkCode, String pisCst, String cofinsCst,
                   String icmsSt, String icmsStMarkup, String icmsStRate, String fcpStRate, String taxClassCode,
                   String cbsRate, String ibsRate) {
        CatalogFiscal fiscal() {
            return new CatalogFiscal(costPrice, marginPercent, barcode, ncm, cest, cfop, origin, icmsRate, ipiRate,
                    pisRate, cofinsRate, issRate, supplierId, supplierCode);
        }

        CatalogDetails details() {
            return new CatalogDetails(complement, packaging, grossWeight, netWeight, volumeFactor, originalCode,
                    manufacturerCode, commissionPercent, freightAmount, supplierPrice, supplierPriceDate,
                    costPriceDate, costFactor, costFactorDate);
        }

        CatalogTaxes taxes() {
            return new CatalogTaxes(discountPercent, discountAmount, icmsCst, icmsBaseReduction, ipiCst,
                    ipiFrameworkCode, pisCst, cofinsCst, icmsSt, icmsStMarkup, icmsStRate, fcpStRate, taxClassCode,
                    cbsRate, ibsRate);
        }
    }

    record Item(UUID catalogItemId, @Size(max = 240) String description, @NotBlank String quantity,
                String unitPrice, String discountAmount, String surchargeAmount) {
    }

    /** A tender received at the counter; methods match the sale_payments check constraint. */
    record SaleTender(@NotNull @Pattern(regexp = "CREDIT_CARD|DEBIT_CARD|CASH|STORE_CREDIT|PIX|COUPON|COURTESY|OTHER") String method,
                   @NotBlank String amount) {
    }

    record Sale(@NotNull UUID customerId, @NotNull @Size(min = 1, max = 200) List<@NotNull @Valid Item> items,
                @NotNull @Min(1) @Max(36) Integer installmentCount, @NotNull LocalDate firstDueDate,
                @Min(1) @Max(365) Integer intervalDays, String taxTotal, @PositiveOrZero Integer version,
                UUID workspaceId, String orderDiscount, String orderSurcharge, String freightAmount, String otherCharges,
                @Size(max = 20) List<@NotNull @Valid SaleTender> payments) {
    }

    record Command(@PositiveOrZero Integer version, @Size(max = 240) String reason) {
    }
}
