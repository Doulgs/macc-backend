package com.andromeda.almach;

import com.andromeda.almach.billing.BillingService;
import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Identifiers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BillingIntegrationTest extends ApiTestSupport {
    private static final String WEBHOOK_SECRET = "whsec_integration_test";
    private static final FakeStripe STRIPE = new FakeStripe();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    @Autowired
    private Environment environment;
    @Autowired
    private BillingService billing;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    @Qualifier("trialNotices")
    private Object notices;

    @DynamicPropertySource
    static void stripe(DynamicPropertyRegistry registry) {
        registry.add("almach.billing.stripe-url", STRIPE::url);
        registry.add("almach.billing.stripe-key", () -> "sk_test_integration");
        registry.add("almach.billing.stripe-webhook-secret", () -> WEBHOOK_SECRET);
    }

    @AfterEach
    void acceptCards() {
        STRIPE.refuseCard = false;
    }

    @Test
    void shouldGiveANewAccountSevenDaysOfFullAccess() throws Exception {
        var owner = register();
        var billing = owner.get("/billing").expect(200);

        assertThat(billing.text("status")).isEqualTo("TRIALING");
        assertThat(billing.body().get("readOnly").asBoolean()).isFalse();
        assertThat(Instant.parse(billing.text("trialEndsAt"))).isBetween(Instant.now().plusSeconds(7 * 86400 - 120), Instant.now().plusSeconds(7 * 86400 + 120));
        assertThat(billing.body().get("plans").size()).isEqualTo(3);
        assertThat(billing.body().get("plans").get(0).get("monthlyPrice").asString()).isEqualTo("59.00");
        owner.financialAccount("10.00");
    }

    @Test
    void shouldOnlyReadAndExportWhenTheTrialEnds() throws Exception {
        var owner = register();
        String account = owner.financialAccount("10.00");
        endTrial(owner);

        var refused = owner.post("/customers", Map.of("name", "Customer")).expect(402);
        assertThat(refused.text("code")).isEqualTo("SUBSCRIPTION_REQUIRED");
        owner.post("/workspaces", Map.of("legalName", "Another")).expect(402);
        assertThat(owner.balance(account)).isEqualTo("10.0000");
        var session = owner.get("/auth/me").expect(200).body();
        assertThat(session.get("subscription").get("readOnly").asBoolean()).isTrue();
        assertThat(session.get("permissions").toString()).contains("reports.export", "financial.read").doesNotContain("financial.write", "users.invite");
        assertThat(owner.post("/exports", Map.of()).status()).isNotEqualTo(402);
    }

    @Test
    void shouldRestoreAccessWithThePlanThatWasPaid() throws Exception {
        var owner = register();
        endTrial(owner);
        String session = checkout(owner, "ESSENTIAL");
        String subscription = STRIPE.pay(session);

        assertThat(notify("checkout.session.completed", """
                {"id":"%s","customer":"%s","subscription":"%s","metadata":{"account_id":"%s","brand_id":"%s"}}
                """.formatted(session, STRIPE.sessions.get(session).get("customer"), subscription,
                STRIPE.sessions.get(session).get("metadata[account_id]"), STRIPE.sessions.get(session).get("metadata[brand_id]")))).isEqualTo(204);

        var billing = owner.get("/billing").expect(200);
        assertThat(billing.text("status")).isEqualTo("ACTIVE");
        assertThat(billing.text("planCode")).isEqualTo("ESSENTIAL");
        owner.post("/customers", Map.of("name", "Customer")).expect(201);
        assertThat(owner.get("/auth/me").body().get("features").toString()).contains("SALES").doesNotContain("WORKFLOWS", "ADVANCED_REPORTS");
        owner.get("/workflows").expect(403);
        owner.post("/billing/checkout", Map.of("planCode", "PROFESSIONAL")).expect(409);
    }

    @Test
    void shouldEndInTheCurrentStateWhenNotificationsRepeatArriveLateOrTogether() throws Exception {
        var owner = register();
        String subscription = subscribe(owner, "PROFESSIONAL");
        String active = STRIPE.subscription(subscription);
        STRIPE.subscriptions.get(subscription).put("status", "past_due");
        String overdue = STRIPE.subscription(subscription);

        var replies = IntStream.range(0, 12).mapToObj(index -> CompletableFuture.supplyAsync(() ->
                notify("customer.subscription.updated", index % 2 == 0 ? active : overdue))).map(CompletableFuture::join).toList();

        assertThat(replies).containsOnly(204);
        assertThat(owner.get("/billing").text("status")).isEqualTo("PAST_DUE");
        owner.post("/customers", Map.of("name", "Customer")).expect(402);

        STRIPE.subscriptions.get(subscription).put("status", "active");
        notify("customer.subscription.updated", overdue);
        assertThat(owner.get("/billing").text("status")).isEqualTo("ACTIVE");
        assertThat(audits(owner)).isEqualTo(3);

        STRIPE.subscriptions.get(subscription).put("status", "canceled");
        notify("customer.subscription.deleted", STRIPE.subscription(subscription));
        assertThat(owner.get("/billing").text("status")).isEqualTo("CANCELED");
        subscribe(owner, "ESSENTIAL");
        notify("customer.subscription.deleted", STRIPE.subscription(subscription));
        assertThat(owner.get("/billing").text("status")).isEqualTo("ACTIVE");
    }

    @Test
    void shouldIgnoreNotificationsThatAreForgedOrBelongToAnotherCustomer() throws Exception {
        var owner = register();
        var stranger = register();
        String subscription = subscribe(owner, "ENTERPRISE");
        String event = STRIPE.subscription(subscription);

        assertThat(send("{\"id\":\"evt_1\"}", null)).isEqualTo(400);
        assertThat(send("{\"id\":\"evt_1\"}", "t=" + Instant.now().getEpochSecond() + ",v1=" + "0".repeat(64))).isEqualTo(400);
        String body = "{\"id\":\"evt_1\"}";
        assertThat(send(body, signature(body, Instant.now().getEpochSecond() - 3600))).isEqualTo(400);

        // A valid signature does not let a subscription move to an account with another customer.
        notify("customer.subscription.updated", event.replace(owner.account, stranger.account));
        assertThat(stranger.get("/billing").text("status")).isEqualTo("TRIALING");
        try (var connection = runtime(); var statement = connection.createStatement();
             var rows = statement.executeQuery("select count(*) from subscriptions")) {
            rows.next();
            assertThat(rows.getLong(1)).isZero();
        }
    }

    @Test
    void shouldCloseThePreviousCheckoutSoTheAccountPaysOnce() {
        var owner = register();
        String first = checkout(owner, "ESSENTIAL");
        String second = checkout(owner, "PROFESSIONAL");
        assertThat(STRIPE.sessions.get(first).get("status")).isEqualTo("expired");

        STRIPE.pay(second);
        owner.post("/billing/checkout", Map.of("planCode", "ESSENTIAL")).expect(409);
        assertThat(owner.post("/billing/refresh", null).expect(200).text("planCode")).isEqualTo("PROFESSIONAL");
    }

    @Test
    void shouldChangePlanOnlyWhenTheCardIsAcceptedAndTheUsageFits() {
        var owner = register();
        subscribe(owner, "PROFESSIONAL");
        STRIPE.refuseCard = true;
        owner.post("/billing/plan", Map.of("planCode", "ENTERPRISE")).expect(422);
        assertThat(owner.get("/billing").text("planCode")).isEqualTo("PROFESSIONAL");
        STRIPE.refuseCard = false;

        owner.post("/workspaces", Map.of("legalName", "Second")).expect(201);
        owner.post("/workspaces", Map.of("legalName", "Third")).expect(201);
        owner.post("/workspaces", Map.of("legalName", "Fourth")).expect(409);
        owner.post("/billing/plan", Map.of("planCode", "ESSENTIAL")).expect(409);
        assertThat(owner.post("/billing/plan", Map.of("planCode", "ENTERPRISE")).expect(200).text("planCode")).isEqualTo("ENTERPRISE");
        owner.post("/workspaces", Map.of("legalName", "Fourth")).expect(201);
        assertThat(owner.post("/billing/portal", null).expect(200).text("url")).startsWith("https://");
    }

    @Test
    void shouldWarnTheOwnerOnceBeforeAndOnceAfterTheTrialEnds() throws Exception {
        var owner = register();
        var unverified = register();
        execute("update users set email_verified_at=now() where email=?", owner.email);
        for (var actor : List.of(owner, unverified)) {
            execute("update subscriptions set trial_ends_at=now()+interval '1 day' where replace(tenant::text,'-','')=lower(?)", actor.account);
        }

        for (int run = 0; run < 2; run++) ReflectionTestUtils.invokeMethod(notices, "run");
        assertThat(messages(owner)).isEqualTo(1);
        endTrial(owner);
        for (int run = 0; run < 2; run++) ReflectionTestUtils.invokeMethod(notices, "run");

        assertThat(messages(owner)).isEqualTo(2);
        assertThat(messages(unverified)).isZero();
    }

    @Test
    void shouldExemptAnAccountAndGiveATrialWhenBillingReturns() throws Exception {
        var owner = register();
        endTrial(owner);
        setExempt(owner, true);
        assertThat(owner.get("/billing").text("status")).isEqualTo("EXEMPT");
        owner.post("/customers", Map.of("name", "Customer")).expect(201);

        setExempt(owner, false);
        assertThat(owner.get("/billing").text("status")).isEqualTo("TRIALING");
        subscribe(owner, "ESSENTIAL");
        assertThatThrownBy(() -> setExempt(owner, true)).isInstanceOf(ApiError.class);
        assertThat(owner.get("/billing").text("status")).isEqualTo("ACTIVE");
    }

    private void setExempt(Actor owner, boolean exempt) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> billing.setExempt(Identifiers.parse(owner.account),
                UUID.fromString("019aa000-0000-7000-8000-000000000001"), exempt));
    }

    private static void execute(String sql, String value) throws Exception {
        try (var connection = superuser(); var statement = connection.prepareStatement(sql)) {
            statement.setString(1, value);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    private static long messages(Actor owner) throws Exception {
        try (var connection = superuser(); var statement = connection.prepareStatement("""
                select count(*) from outbox_events where aggregate_type='SUBSCRIPTION' and replace(tenant::text,'-','')=lower(?)
                """)) {
            statement.setString(1, owner.account);
            var rows = statement.executeQuery();
            rows.next();
            return rows.getLong(1);
        }
    }

    private String checkout(Actor owner, String plan) {
        String url = owner.post("/billing/checkout", Map.of("planCode", plan)).expect(200).text("url");
        return url.substring(url.lastIndexOf('/') + 1);
    }

    private String subscribe(Actor owner, String plan) {
        String subscription = STRIPE.pay(checkout(owner, plan));
        assertThat(notify("customer.subscription.created", STRIPE.subscription(subscription))).isEqualTo(204);
        assertThat(owner.get("/billing").text("status")).isEqualTo("ACTIVE");
        return subscription;
    }

    private int notify(String type, String object) {
        String body = "{\"id\":\"evt_test\",\"type\":\"" + type + "\",\"data\":{\"object\":" + object + "}}";
        return send(body, signature(body, Instant.now().getEpochSecond()));
    }

    private int send(String body, String signature) {
        try {
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + environment.getProperty("local.server.port")
                    + "/api/v1/billing/webhook")).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
            if (signature != null) request.header("Stripe-Signature", signature);
            return HTTP.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String signature(String body, long time) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return "t=" + time + ",v1=" + HexFormat.of().formatHex(mac.doFinal((time + "." + body).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void endTrial(Actor owner) throws Exception {
        try (var connection = superuser(); var statement = connection.prepareStatement(
                "update subscriptions set trial_ends_at=now()-interval '1 minute' where replace(tenant::text,'-','')=lower(?)")) {
            statement.setString(1, owner.account);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    /** Status or plan changes made by notifications. */
    private static long audits(Actor owner) throws Exception {
        try (var connection = superuser(); var statement = connection.prepareStatement("""
                select count(*) from audit_logs where entity_type='SUBSCRIPTION' and actor_user_id is null
                  and replace(tenant::text,'-','')=lower(?)
                """)) {
            statement.setString(1, owner.account);
            try (var rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }
}
