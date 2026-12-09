package com.andromeda.almach.shared;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;

@Aspect
@Component
class ApiMetrics {
    private final MeterRegistry registry;

    ApiMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    @Around("@within(org.springframework.web.bind.annotation.RestController) && execution(* com.andromeda.almach..*(..))")
    Object measure(ProceedingJoinPoint operation) throws Throwable {
        Timer.Sample sample = Timer.start(registry);
        String outcome = "success";
        try {
            return operation.proceed();
        } catch (Throwable error) {
            outcome = error instanceof ApiError ? "rejected" : "error";
            throw error;
        } finally {
            sample.stop(registry.timer("almach.api.operation",
                    "controller", operation.getSignature().getDeclaringType().getSimpleName(),
                    "operation", operation.getSignature().getName(), "outcome", outcome));
        }
    }
}
