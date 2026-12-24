package com.andromeda.almach.shared;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Set;

/** Stops a production start whose configuration would only fail later, in front of customers. */
@Component
@Profile("production")
class ProductionSettings {
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1");

    ProductionSettings(@Value("${almach.bff-secret}") String bffSecret,
                       @Value("${almach.frontend-url}") String frontendUrl,
                       @Value("${almach.dev-mode}") boolean devMode,
                       @Value("${almach.mail-from}") String mailFrom,
                       @Value("${spring.mail.host:}") String mailHost,
                       @Value("${almach.billing.stripe-key}") String stripeKey,
                       @Value("${almach.billing.stripe-webhook-secret}") String webhookSecret) {
        if (devMode) throw new IllegalStateException("ALMACH_DEV_MODE must be off in production");
        if (bffSecret.isBlank()) throw new IllegalStateException("Configure BACKEND_BFF_SECRET");
        URI frontend = URI.create(frontendUrl);
        if (!"https".equals(frontend.getScheme()) && !LOCAL_HOSTS.contains(String.valueOf(frontend.getHost()))) {
            throw new IllegalStateException("FRONTEND_URL must use https in production");
        }
        if (!stripeKey.isBlank() && webhookSecret.isBlank())
            throw new IllegalStateException("STRIPE_SECRET_KEY requires STRIPE_WEBHOOK_SECRET");
        if (stripeKey.isBlank() || !stripeKey.contains("_live_")) {
            LoggerFactory.getLogger(ProductionSettings.class).warn(
                    "Stripe is not configured with a live key: customers will not be charged");
        }
        if (mailFrom.isBlank() || mailHost.isBlank()) {
            LoggerFactory.getLogger(ProductionSettings.class).warn(
                    "SMTP is not configured: verification, invitation and password recovery e-mails will not be sent");
        }
    }
}
