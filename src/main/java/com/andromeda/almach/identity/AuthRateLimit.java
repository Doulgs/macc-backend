package com.andromeda.almach.identity;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.TrustedBrand;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

@Component
class AuthRateLimit {
    private final ConcurrentHashMap<String, Counter> attempts = new ConcurrentHashMap<>();
    private final TrustedBrand brand;

    AuthRateLimit(TrustedBrand brand) {
        this.brand = brand;
    }

    void take(HttpServletRequest request, String action, String identifier, int limit) {
        String address = brand.clientAddress(request);
        count(action + ":" + address, limit * 25);
        if (identifier != null) count(action + ":" + address + ":" + Tokens.hash(identifier), limit);
    }

    private void count(String key, int limit) {
        long now = System.currentTimeMillis();
        var state = attempts.compute(key, (ignored, current) -> current == null || current.reset() <= now
                ? new Counter(now + 60_000, 1) : new Counter(current.reset(), Math.min(limit + 1, current.count() + 1)));
        if (state.count() > limit) {
            throw new ApiError(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Aguarde um minuto e tente novamente.");
        }
    }

    @Scheduled(fixedDelay = 60_000)
    void purge() {
        long now = System.currentTimeMillis();
        attempts.entrySet().removeIf(entry -> entry.getValue().reset() <= now);
    }

    private record Counter(long reset, int count) {
    }
}
