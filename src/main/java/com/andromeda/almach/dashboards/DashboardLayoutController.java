package com.andromeda.almach.dashboards;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/dashboards/{dashboardKey}/layout")
class DashboardLayoutController {
    private final DashboardLayouts layouts;

    DashboardLayoutController(DashboardLayouts layouts) {
        this.layouts = layouts;
    }

    @GetMapping
    Map<String, Object> get(@PathVariable String dashboardKey) {
        return layouts.get(dashboardKey);
    }

    @PutMapping
    Map<String, Object> save(@PathVariable String dashboardKey, @RequestBody Map<String, Object> input) {
        return layouts.save(dashboardKey, input.get("layout"));
    }

    /** Restores the default layout by removing the user's saved one. */
    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reset(@PathVariable String dashboardKey) {
        layouts.reset(dashboardKey);
    }
}
