package com.andromeda.almach.reports;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
class ReportController {
    private static final Map<String, List<String>> CSV_COLUMNS = Map.of(
            "cashflow", List.of("date", "income", "expense", "projectedIncome", "projectedExpense"),
            "categories", List.of("categoryId", "name", "income", "expense"),
            "dre", List.of("categoryId", "name", "income", "expense"),
            "aging", List.of("type", "bucket", "count", "amount"),
            "sales", List.of("date", "customerId", "customer", "count", "total"),
            "sales-items", List.of("catalogItemId", "item", "quantity", "total")
    );
    private final Reports reports;

    ReportController(Reports reports) {
        this.reports = reports;
    }

    private static String csvValue(Object value) {
        if (value == null) return "\"\"";
        String text = value.toString();
        String trimmed = text.stripLeading();
        if (value instanceof String && (!trimmed.isEmpty() && "=+-@＝＋－＠".indexOf(trimmed.charAt(0)) >= 0)
                && !trimmed.matches("-?[0-9]+(?:\\.[0-9]+)?")) text = "'" + text;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    @GetMapping("/dashboard/{kind}")
    Object dashboard(@PathVariable String kind, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
                     @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
                     @RequestParam(required = false) UUID accountId) {
        return reports.dashboard(kind, startDate, endDate, accountId);
    }

    @GetMapping("/reports/{kind}")
    Object report(@PathVariable String kind, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
                  @RequestParam(required = false) UUID accountId) {
        return reports.report(kind, startDate, endDate, accountId, false);
    }

    @PostMapping("/exports")
    ResponseEntity<byte[]> export(@Valid @RequestBody ExportInput input) {
        var columns = CSV_COLUMNS.get(input.report);
        var rows = reports.report(input.report, input.startDate, input.endDate, input.accountId, true);
        StringBuilder csv = new StringBuilder("\uFEFF").append(String.join(",", columns)).append("\r\n");
        for (var row : rows) {
            csv.append(String.join(",", columns.stream().map(column -> csvValue(row.get(column))).toList())).append("\r\n");
        }
        return ResponseEntity.ok().contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"hourtech-" + input.report + ".csv\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store").body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    record ExportInput(
            @Pattern(regexp = "cashflow|categories|aging|sales|sales-items|dre") @jakarta.validation.constraints.NotNull String report,
            LocalDate startDate, LocalDate endDate, UUID accountId) {
    }
}
