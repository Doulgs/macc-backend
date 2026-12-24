package com.andromeda.almach.agenda;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/agenda-items")
class AgendaController {
    private final AgendaService agenda;

    AgendaController(AgendaService agenda) {
        this.agenda = agenda;
    }

    @GetMapping
    List<Map<String, Object>> list() {
        return agenda.list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> create(@Valid @RequestBody Item input,
                               @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return agenda.create(input, key);
    }

    @PutMapping("/{id}")
    Map<String, Object> replace(@PathVariable UUID id, @Valid @RequestBody Item input) {
        return agenda.replace(id, input);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        agenda.delete(id);
    }

    record Item(@NotNull @Pattern(regexp = "EVENT|TASK") String kind, @NotBlank @Size(max = 160) String title, LocalDate date,
                @NotNull @Pattern(regexp = "CONFIRMED|BUSY|DECLINED|TODO|IN_PROGRESS|DONE") String status, Boolean allDay,
                @Pattern(regexp = TIME) String startTime, @Pattern(regexp = TIME) String endTime,
                @Size(max = 200) String location) {
        private static final String TIME = "([01][0-9]|2[0-3]):[0-5][0-9]";

        Item {
            allDay = Boolean.TRUE.equals(allDay);
        }
    }
}
