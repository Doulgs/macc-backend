package com.andromeda.almach.billing;

import com.andromeda.almach.shared.ApiError;
import com.andromeda.almach.shared.Audit;
import com.andromeda.almach.shared.Identifiers;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.*;

/**
 * Keeps the subscription of an account equal to the one in Stripe. The local row is always locked before Stripe is read,
 * so repeated, late or concurrent notifications end in the current state.
 */
@Service
public class BillingService {
    private static final Logger LOG = LoggerFactory.getLogger(BillingService.class);
    private static final UUID HOURTECH = UUID.fromString("019aa000-0000-7000-8000-000000000001");
    private static final String TRIAL_PLAN = "ENTERPRISE";
    private static final Set<String> LIVE = Set.of("ACTIVE", "PAST_DUE");
    private static final Set<String> EVENTS = Set.of("checkout.session.completed", "customer.subscription.created",
            "customer.subscription.updated", "customer.subscription.deleted", "customer.subscription.paused",
            "customer.subscription.resumed");
    private final SqlStore store;
    private final Scope scope;
    private final Audit audit;
    private final StripeGateway stripe;
    private final String frontend;
    private final int trialDays;

    BillingService(SqlStore store, Scope scope, Audit audit, StripeGateway stripe,
                   @Value("${almach.frontend-url}") String frontend, @Value("${almach.billing.trial-days}") int trialDays) {
        this.store = store;
        this.scope = scope;
        this.audit = audit;
        this.stripe = stripe;
        this.frontend = frontend.replaceAll("/+$", "");
        this.trialDays = trialDays;
    }

    /** Called inside the registration. Accounts of partner brands, or created with billing off, are not billed. */
    public void start(UUID tenant, UUID owner) {
        if (scope.billingEnabled() && HOURTECH.equals(owner)) {
            store.update("""
                    insert into subscriptions (tenant,tenant_owner,plan_code,status,trial_ends_at)
                    values (?,?,?,'TRIALING',now()+make_interval(days => ?))
                    """, tenant, owner, TRIAL_PLAN, trialDays);
        } else {
            store.update("insert into subscriptions (tenant,tenant_owner,status) values (?,?,'EXEMPT')", tenant, owner);
        }
    }

    /** Decided by the platform operator, whose scope the caller restores. An account back to billing gets a new trial. */
    public void setExempt(UUID tenant, UUID owner, boolean exempt) {
        if (!exempt && !scope.billingEnabled()) throw ApiError.conflict("A cobrança não está ativa.");
        if (!exempt && !HOURTECH.equals(owner)) throw ApiError.conflict("Contas de marcas parceiras não têm cobrança pelo sistema.");
        scope.bind(tenant, owner, null);
        var subscription = store.require("select * from subscriptions where tenant=? for update", tenant);
        if (exempt == "EXEMPT".equals(subscription.get("status"))) return;
        if (exempt) {
            if (LIVE.contains(subscription.get("status")))
                throw ApiError.conflict("A conta tem uma assinatura na Stripe. Cancele a assinatura antes de isentar.");
            String openSession = (String) subscription.get("checkoutSessionId");
            if (openSession != null && scope.billingEnabled() && !closeCheckout(openSession))
                throw ApiError.conflict("A conta acabou de pagar uma assinatura. Cancele a assinatura antes de isentar.");
            store.update("update subscriptions set status='EXEMPT',checkout_session_id=null,updated_at=now() where tenant=?", tenant);
        } else {
            store.update("""
                    update subscriptions set status='TRIALING',plan_code=?,trial_ends_at=now()+make_interval(days => ?),
                        trial_notice=null,updated_at=now() where tenant=?
                    """, TRIAL_PLAN, trialDays, tenant);
        }
    }

    @Transactional(readOnly = true)
    BillingController.Overview overview() {
        return overview(admin());
    }

    @Transactional
    BillingController.Redirect checkout(String planCode) {
        var context = billable();
        var subscription = lock(context.tenant());
        if (LIVE.contains(subscription.get("status")) && subscription.get("stripeSubscriptionId") != null)
            throw ApiError.conflict("A conta já tem uma assinatura. Altere o plano ou a forma de pagamento.");
        var plan = plan(planCode);
        verifyUsage(context, plan);
        String openSession = (String) subscription.get("checkoutSessionId");
        if (openSession != null && !closeCheckout(openSession))
            throw ApiError.conflict("Já existe um pagamento concluído. Atualize a página para ver a assinatura.");

        String customer = (String) subscription.get("stripeCustomerId");
        if (customer == null) customer = createCustomer(context);
        var form = new LinkedHashMap<String, String>();
        form.put("mode", "subscription");
        form.put("customer", customer);
        form.put("locale", "pt-BR");
        form.put("payment_method_types[0]", "card");
        form.put("line_items[0][price]", price(plan));
        form.put("line_items[0][quantity]", "1");
        form.put("success_url", frontend + "/configuracoes/plano?checkout=concluido");
        form.put("cancel_url", frontend + "/configuracoes/plano");
        for (String prefix : List.of("metadata", "subscription_data[metadata]")) {
            form.put(prefix + "[account_id]", Identifiers.format(context.tenant()));
            form.put(prefix + "[brand_id]", Identifiers.format(context.owner()));
        }
        var session = stripe.post("checkout/sessions", form, null);
        store.update("update subscriptions set stripe_customer_id=?,checkout_session_id=?,updated_at=now() where tenant=?",
                customer, StripeGateway.text(session, "id"), context.tenant());
        audit.record(context, "CHECKOUT", "SUBSCRIPTION", (UUID) subscription.get("id"));
        return new BillingController.Redirect(StripeGateway.text(session, "url"));
    }

    @Transactional
    BillingController.Redirect portal() {
        var context = billable();
        String customer = (String) lock(context.tenant()).get("stripeCustomerId");
        if (customer == null) throw ApiError.conflict("A conta ainda não tem uma assinatura.");
        var session = stripe.post("billing_portal/sessions", Map.of("customer", customer, "locale", "pt-BR",
                "return_url", frontend + "/configuracoes/plano?checkout=portal"), null);
        return new BillingController.Redirect(StripeGateway.text(session, "url"));
    }

    @Transactional
    BillingController.Overview changePlan(String planCode) {
        var context = billable();
        var subscription = lock(context.tenant());
        String id = (String) subscription.get("stripeSubscriptionId");
        if (id == null || !"ACTIVE".equals(subscription.get("status")))
            throw ApiError.conflict("Regularize a assinatura antes de trocar de plano.");
        if (planCode.equals(subscription.get("planCode"))) throw ApiError.conflict("Este já é o plano atual.");
        var plan = plan(planCode);
        verifyUsage(context, plan);
        var item = stripe.get("subscriptions/" + id).path("items").path("data").path(0);
        // The difference is charged now. If the card is refused, Stripe keeps the current plan.
        var updated = stripe.post("subscriptions/" + id, Map.of("items[0][id]", StripeGateway.text(item, "id"),
                "items[0][price]", price(plan), "proration_behavior", "always_invoice",
                "payment_behavior", "error_if_incomplete"), null);
        apply(context, subscription, updated);
        return overview(context);
    }

    /** Reads Stripe on the return from checkout, which may come before the notification. */
    @Transactional
    BillingController.Overview refresh() {
        var context = billable();
        var subscription = lock(context.tenant());
        String checkout = (String) subscription.get("checkoutSessionId");
        String id = checkout == null ? null : StripeGateway.text(stripe.get("checkout/sessions/" + checkout), "subscription");
        if (id == null) id = (String) subscription.get("stripeSubscriptionId");
        if (id != null) apply(context, subscription, stripe.get("subscriptions/" + id));
        return overview(context);
    }

    @Transactional
    void receive(String body, String signature) {
        var event = stripe.event(body, signature);
        String type = StripeGateway.text(event, "type");
        if (type == null || !EVENTS.contains(type)) return;
        var object = event.path("data").path("object");
        String id = StripeGateway.text(object, type.startsWith("checkout.") ? "subscription" : "id");
        String account = StripeGateway.text(object.path("metadata"), "account_id");
        String brand = StripeGateway.text(object.path("metadata"), "brand_id");
        // Other products may share the Stripe account.
        if (id == null || account == null || brand == null) return;
        UUID tenant = Scope.uuid(account);
        UUID owner = Scope.uuid(brand);
        scope.bind(tenant, owner, null);
        var subscription = store.row("select * from subscriptions where tenant=? for update", tenant);
        if (subscription == null || !Objects.equals(subscription.get("stripeCustomerId"), StripeGateway.text(object, "customer"))) {
            LOG.warn("Ignored Stripe event {}: it does not match the customer of the account", StripeGateway.text(event, "id"));
            return;
        }
        apply(new Scope.Context(tenant, owner, null, null, null, null), subscription, stripe.get("subscriptions/" + id));
    }

    private void apply(Scope.Context context, Map<String, Object> current, JsonNode remote) {
        String id = StripeGateway.text(remote, "id");
        String status = status(StripeGateway.text(remote, "status"));
        boolean adopted = id != null && id.equals(current.get("stripeSubscriptionId"));
        if (!Objects.equals(current.get("stripeCustomerId"), StripeGateway.text(remote, "customer"))) return;
        if (!adopted) {
            // Only a live subscription replaces the trial or an ended subscription.
            if (!"ACTIVE".equals(status)) return;
            if (current.get("stripeSubscriptionId") != null && LIVE.contains(current.get("status"))) {
                LOG.error("Account {} has a second live Stripe subscription: {}", context.tenant(), id);
                return;
            }
        }
        var item = remote.path("items").path("data").path(0);
        String planCode = StripeGateway.text(item.path("price").path("metadata"), "plan_code");
        if (planCode == null || store.row("select code from plans where code=?", planCode) == null) {
            LOG.error("Stripe subscription {} has a price without a known plan", id);
            planCode = (String) current.get("planCode");
        }
        var periodEnd = item.path("current_period_end");
        boolean ending = remote.path("cancel_at_period_end").asBoolean(false) || remote.path("cancel_at").isNumber();
        store.update("""
                update subscriptions set stripe_subscription_id=?,plan_code=?,status=?,current_period_end=?,
                    cancel_at_period_end=?,checkout_session_id=case when ? then checkout_session_id end,updated_at=now()
                where tenant=?
                """, id, planCode, status, periodEnd.isNumber() ? Instant.ofEpochSecond(periodEnd.longValue()) : null,
                ending, adopted, context.tenant());
        if (!status.equals(current.get("status")) || !planCode.equals(current.get("planCode")))
            audit.record(context, status, "SUBSCRIPTION", (UUID) current.get("id"));
    }

    private static String status(String remote) {
        return switch (remote == null ? "" : remote) {
            case "active", "trialing" -> "ACTIVE";
            case "canceled", "incomplete_expired" -> "CANCELED";
            default -> "PAST_DUE";
        };
    }

    private Scope.Context admin() {
        var context = scope.account();
        if (!scope.accountAdmin(context)) throw ApiError.forbidden();
        return context;
    }

    private Scope.Context billable() {
        var context = admin();
        if (!scope.billingEnabled()) throw ApiError.conflict("A cobrança não está ativa.");
        return context;
    }

    private Map<String, Object> lock(UUID tenant) {
        var subscription = store.require("select * from subscriptions where tenant=? for update", tenant);
        if ("EXEMPT".equals(subscription.get("status"))) throw ApiError.conflict("Esta conta não tem cobrança pelo sistema.");
        return subscription;
    }

    private Map<String, Object> plan(String code) {
        return store.require("select code,name,monthly_price,max_workspaces,max_seats from plans where code=? and status='ACTIVE'", code);
    }

    private void verifyUsage(Scope.Context context, Map<String, Object> plan) {
        long workspaces = workspaces(context.tenant());
        long seats = seats(context.tenant());
        int maxWorkspaces = (Integer) plan.get("maxWorkspaces");
        int maxSeats = (Integer) plan.get("maxSeats");
        if (workspaces > maxWorkspaces || seats > maxSeats)
            throw ApiError.conflict("O plano " + plan.get("name") + " permite até " + maxWorkspaces + " empresa(s) e " + maxSeats
                    + " usuários. A conta usa " + workspaces + " empresa(s) e " + seats + " usuário(s).");
    }

    private long workspaces(UUID tenant) {
        return store.scalar("select count(*) from workspaces where tenant=? and status='ACTIVE'", Long.class, tenant);
    }

    private long seats(UUID tenant) {
        return store.scalar("""
                select count(distinct m.user_id) from workspace_members m
                join accounts_users a on a.tenant=m.tenant and a.user_id=m.user_id and a.status='ACTIVE'
                where m.tenant=? and m.status='ACTIVE'
                """, Long.class, tenant);
    }

    /** Leaves no payable session behind, so the account cannot pay twice. */
    private boolean closeCheckout(String id) {
        String status = StripeGateway.text(stripe.get("checkout/sessions/" + id), "status");
        if ("open".equals(status)) status = StripeGateway.text(stripe.post("checkout/sessions/" + id + "/expire", Map.of(), null), "status");
        return "expired".equals(status);
    }

    private String createCustomer(Scope.Context context) {
        var account = store.require("select a.name,u.email from accounts a join users u on u.id=? where a.id=?",
                context.userId(), context.tenant());
        return StripeGateway.text(stripe.post("customers", Map.of("name", (String) account.get("name"),
                "email", (String) account.get("email"), "preferred_locales[0]", "pt-BR",
                "metadata[account_id]", Identifiers.format(context.tenant())),
                "customer-" + context.tenant() + "-" + context.userId()), "id");
    }

    /** A price in Stripe never changes, so each value has its own lookup key and is created on first use. */
    private String price(Map<String, Object> plan) {
        long cents = SqlStore.decimal(plan, "monthlyPrice").movePointRight(2).longValueExact();
        String lookup = "hourtech_" + plan.get("code").toString().toLowerCase(Locale.ROOT) + "_brl_month_" + cents;
        var found = stripe.get("prices?" + StripeGateway.encode(Map.of("lookup_keys[]", lookup, "active", "true"))).path("data");
        if (!found.isEmpty()) return StripeGateway.text(found.path(0), "id");
        return StripeGateway.text(stripe.post("prices", Map.of("currency", "brl", "unit_amount", Long.toString(cents),
                "recurring[interval]", "month", "lookup_key", lookup, "product_data[name]", "HourTech " + plan.get("name"),
                "metadata[plan_code]", plan.get("code").toString()), lookup), "id");
    }

    private BillingController.Overview overview(Scope.Context context) {
        var row = store.require("select * from subscriptions where tenant=?", context.tenant());
        var features = new HashMap<String, List<String>>();
        store.rows("select plan_code,feature_key from plan_features order by plan_code,feature_key").forEach(feature ->
                features.computeIfAbsent((String) feature.get("planCode"), code -> new ArrayList<>()).add((String) feature.get("featureKey")));
        var plans = store.rows("""
                select code,name,monthly_price,max_workspaces,max_seats,monthly_credits from plans where status='ACTIVE' order by position
                """).stream().map(plan -> new BillingController.Plan((String) plan.get("code"), (String) plan.get("name"),
                (String) plan.get("monthlyPrice"), (Integer) plan.get("maxWorkspaces"), (Integer) plan.get("maxSeats"),
                (Integer) plan.get("monthlyCredits"), features.getOrDefault((String) plan.get("code"), List.of()))).toList();
        return new BillingController.Overview(scope.billingEnabled(), (String) row.get("status"),
                scope.subscription(context.tenant()).readOnly(), (String) row.get("planCode"), (Instant) row.get("trialEndsAt"),
                (Instant) row.get("currentPeriodEnd"), Boolean.TRUE.equals(row.get("cancelAtPeriodEnd")),
                row.get("stripeSubscriptionId") != null, workspaces(context.tenant()), seats(context.tenant()), plans);
    }
}
