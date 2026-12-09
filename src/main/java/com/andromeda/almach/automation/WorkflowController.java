package com.andromeda.almach.automation;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
class WorkflowController {
    private final WorkflowService service;

    WorkflowController(WorkflowService service) {
        this.service = service;
    }

    @GetMapping("/workflows")
    List<WorkflowService.View> list() {
        return service.list();
    }

    @PostMapping("/workflows")
    @ResponseStatus(HttpStatus.CREATED)
    WorkflowService.View create(@Valid @RequestBody WorkflowService.Input input) {
        return service.create(input);
    }

    @GetMapping("/workflows/{id}")
    WorkflowService.View get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PatchMapping("/workflows/{id}")
    WorkflowService.View update(@PathVariable UUID id, @Valid @RequestBody WorkflowService.Input input) {
        return service.update(id, input);
    }

    @PostMapping("/workflows/{id}/publish")
    WorkflowService.View publish(@PathVariable UUID id) {
        return service.publish(id);
    }

    @PostMapping("/workflows/{id}/pause")
    WorkflowService.View pause(@PathVariable UUID id) {
        return service.pause(id);
    }

    @GetMapping("/workflows/{id}/runs")
    List<WorkflowService.Run> runs(@PathVariable UUID id) {
        return service.runs(id);
    }

    @GetMapping("/notifications")
    List<WorkflowService.Notice> notifications() {
        return service.notifications();
    }

    @PostMapping("/notifications/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void read(@PathVariable UUID id) {
        service.readNotice(id);
    }
}
