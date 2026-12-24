package com.andromeda.almach.billing;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/api/v1/billing")
class BillingController {
    private final BillingService billing;

    BillingController(BillingService billing) {
        this.billing = billing;
    }

    @GetMapping
    Overview overview() {
        return billing.overview();
    }

    @PostMapping("/checkout")
    Redirect checkout(@Valid @RequestBody PlanInput input) {
        return billing.checkout(input.planCode());
    }

    @PostMapping("/portal")
    Redirect portal() {
        return billing.portal();
    }

    @PostMapping("/plan")
    Overview changePlan(@Valid @RequestBody PlanInput input) {
        return billing.changePlan(input.planCode());
    }

    @PostMapping("/refresh")
    Overview refresh() {
        return billing.refresh();
    }

    @PostMapping("/webhook")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void webhook(@RequestBody String body, @RequestHeader(value = "Stripe-Signature", required = false) String signature) {
        billing.receive(body, signature);
    }

    record PlanInput(@NotNull @Pattern(regexp = "[A-Z][A-Z_]{1,31}") String planCode) {
    }

    record Redirect(String url) {
    }

    record Plan(String code, String name, String monthlyPrice, int maxWorkspaces, int maxSeats, int monthlyCredits, List<String> features) {
    }

    record Overview(boolean enabled, String status, boolean readOnly, String planCode, Instant trialEndsAt,
                    Instant currentPeriodEnd, boolean cancelAtPeriodEnd, boolean portalAvailable,
                    long workspaces, long seats, List<Plan> plans) {
    }
}
