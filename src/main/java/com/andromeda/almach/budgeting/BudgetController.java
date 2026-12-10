package com.andromeda.almach.budgeting;

import com.andromeda.almach.shared.WorkspaceRecords.Filter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/budgets")
class BudgetController {
    private final BudgetService budgets;

    BudgetController(BudgetService budgets) {
        this.budgets = budgets;
    }

    @GetMapping
    Object list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                @RequestParam(required = false) String q, @RequestParam(required = false) String status,
                @RequestParam(required = false) LocalDate startDate, @RequestParam(required = false) LocalDate endDate,
                @RequestParam(required = false) String sort) {
        return budgets.list(new Filter(page, size, q, status, startDate, endDate, sort, null, null, null, null));
    }

    @GetMapping("/{id}")
    Object get(@PathVariable UUID id) {
        return budgets.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Object create(@Valid @RequestBody Write input) {
        return budgets.create(input);
    }

    @PatchMapping("/{id}")
    Object patch(@PathVariable UUID id, @Valid @RequestBody Write input) {
        return budgets.patch(id, input);
    }

    @PostMapping("/{id}/{action:submit|approve|reject|activate|close|archive}")
    Object command(@PathVariable UUID id, @PathVariable String action, @Valid @RequestBody(required = false) Command input) {
        return budgets.command(id, action, input);
    }

    record Line(@NotNull UUID categoryId, @NotBlank String limitAmount, String alertPercentage,
                @Size(max = 500) String notes) {
    }

    record Write(@NotBlank @Size(max = 160) String name, @NotNull LocalDate periodStart, @NotNull LocalDate periodEnd,
                 @PositiveOrZero Integer version, @NotNull @Size(min = 1, max = 150) List<@NotNull @Valid Line> lines,
                 UUID workspaceId) {
    }

    record Command(@PositiveOrZero Integer version, @Size(max = 500) String comment) {
    }
}
