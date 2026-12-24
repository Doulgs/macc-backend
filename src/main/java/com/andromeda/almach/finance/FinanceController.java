package com.andromeda.almach.finance;

import com.andromeda.almach.shared.WorkspaceRecords.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.HandlerMapping;

import java.time.LocalDate;
import java.util.UUID;

import static com.andromeda.almach.finance.FinanceRequests.*;

@RestController
@RequestMapping("/api/v1")
class FinanceController {
    private final FinanceService finance;
    private final ObligationService obligations;
    private final SaleReceipts saleReceipts;

    FinanceController(FinanceService finance, ObligationService obligations, SaleReceipts saleReceipts) {
        this.saleReceipts = saleReceipts;
        this.finance = finance;
        this.obligations = obligations;
    }

    @GetMapping({"/financial-accounts", "/financial-categories", "/categories", "/transactions", "/transfers", "/payables", "/receivables"})
    Object list(HttpServletRequest request,
                @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                @RequestParam(required = false) String q, @RequestParam(required = false) String status,
                @RequestParam(required = false) LocalDate startDate, @RequestParam(required = false) LocalDate endDate,
                @RequestParam(required = false) String sort, @RequestParam(required = false) UUID financialAccountId,
                @RequestParam(required = false) UUID categoryId, @RequestParam(required = false) String type,
                @RequestParam(required = false) String kind) {
        String resource = resource(request);
        var filter = new Filter(page, size, q, status, startDate, endDate, sort, financialAccountId, categoryId, type, kind);
        return resource.equals("payables") || resource.equals("receivables")
                ? obligations.list(resource, filter) : finance.list(resource, filter);
    }

    @GetMapping({"/financial-accounts/{id}", "/financial-categories/{id}", "/categories/{id}", "/transactions/{id}",
            "/transfers/{id}", "/payables/{id}", "/receivables/{id}"})
    Object get(HttpServletRequest request, @PathVariable UUID id) {
        String resource = resource(request);
        return resource.equals("payables") || resource.equals("receivables")
                ? obligations.get(resource, id) : finance.get(resource, id);
    }

    @GetMapping("/sale-payment-accounts")
    Object salePaymentAccounts() {
        return saleReceipts.read();
    }

    @PutMapping("/sale-payment-accounts")
    Object saveSalePaymentAccounts(@Valid @RequestBody SalePaymentAccounts input) {
        return saleReceipts.save(input);
    }

    @PostMapping("/financial-accounts")
    @ResponseStatus(HttpStatus.CREATED)
    Object createAccount(@Valid @RequestBody Account input) {
        return finance.createAccount(input);
    }

    @PatchMapping("/financial-accounts/{id}")
    Object patchAccount(@PathVariable UUID id, @Valid @RequestBody AccountPatch input) {
        return finance.patchAccount(id, input);
    }

    @PostMapping({"/financial-categories", "/categories"})
    @ResponseStatus(HttpStatus.CREATED)
    Object createCategory(@Valid @RequestBody Category input) {
        return finance.createCategory(input);
    }

    @PatchMapping({"/financial-categories/{id}", "/categories/{id}"})
    Object patchCategory(@PathVariable UUID id, @Valid @RequestBody CategoryPatch input) {
        return finance.patchCategory(id, input);
    }

    @PostMapping("/transactions")
    @ResponseStatus(HttpStatus.CREATED)
    Object createEntry(@Valid @RequestBody Entry input, @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return finance.createEntry(input, key);
    }

    @PatchMapping("/transactions/{id}")
    Object patchEntry(@PathVariable UUID id, @Valid @RequestBody EntryPatch input) {
        return finance.patchEntry(id, input);
    }

    @PostMapping("/transactions/{id}/{action:confirm|cancel|reverse}")
    Object entryCommand(@PathVariable UUID id, @PathVariable String action, @Valid @RequestBody(required = false) Reverse input,
                        @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return finance.entryCommand(id, action, input, key);
    }

    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    Object transfer(@Valid @RequestBody Transfer input, @RequestHeader("Idempotency-Key") String key) {
        return finance.transfer(input, key);
    }

    @PostMapping({"/payables", "/receivables"})
    @ResponseStatus(HttpStatus.CREATED)
    Object createObligation(HttpServletRequest request, @Valid @RequestBody Obligation input) {
        return obligations.create(resource(request), input);
    }

    @PatchMapping({"/payables/{id}", "/receivables/{id}"})
    Object patchObligation(HttpServletRequest request, @PathVariable UUID id, @Valid @RequestBody ObligationPatch input) {
        return obligations.patch(resource(request), id, input);
    }

    @PostMapping({"/payables/{id}/cancel", "/receivables/{id}/cancel"})
    Object cancelObligation(HttpServletRequest request, @PathVariable UUID id) {
        return obligations.cancel(resource(request), id);
    }

    @PostMapping({"/payables/{id}/payments", "/receivables/{id}/payments"})
    @ResponseStatus(HttpStatus.CREATED)
    Object payment(HttpServletRequest request, @PathVariable UUID id, @Valid @RequestBody Payment input,
                   @RequestHeader("Idempotency-Key") String key) {
        return obligations.pay(resource(request), id, input, key);
    }

    @PostMapping("/payments/{id}/reverse")
    Object reversePayment(@PathVariable UUID id, @Valid @RequestBody(required = false) Reverse input,
                          @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return obligations.reverse(id, input, key);
    }

    private String resource(HttpServletRequest request) {
        String pattern = (String) request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern.substring("/api/v1/".length()).split("/", 2)[0];
    }
}
