package com.andromeda.almach.assistant;

import com.andromeda.almach.realtime.Realtime;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Credits of the account. credit_entries has every change and credit_balances has the current sum, always updated together
 * with the row of the account locked. All methods run inside the transaction of the caller.
 */
@Component
class Credits {
    private static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    private static final BigDecimal CREDITS_PER_DOLLAR = new BigDecimal(1000);
    private static final BigDecimal MILLION = new BigDecimal(1_000_000);
    /** Providers charge more to write their cache than to read plain text. */
    private static final BigDecimal CACHE_WRITE = new BigDecimal("1.25");
    private final SqlStore store;
    private final Scope scope;
    private final Realtime realtime;
    private final int trialCredits;
    private final int exemptCredits;
    private final int ownKeyCredits;

    Credits(SqlStore store, Scope scope, Realtime realtime, @Value("${almach.assistant.trial-credits}") int trialCredits,
            @Value("${almach.assistant.exempt-credits}") int exemptCredits, @Value("${almach.assistant.own-key-credits}") int ownKeyCredits) {
        this.store = store;
        this.scope = scope;
        this.realtime = realtime;
        this.trialCredits = trialCredits;
        this.exemptCredits = exemptCredits;
        this.ownKeyCredits = ownKeyCredits;
    }

    /** Renews the month when it changed and adds the difference when the plan grew. */
    Map<String, Object> balance(Scope.Context context) {
        LocalDate month = LocalDate.now(ZONE).withDayOfMonth(1);
        int allowance = allowance(context.tenant());
        var current = store.row("select * from credit_balances where tenant=?", context.tenant());
        if (current == null || !month.equals(current.get("periodStart")) || (Integer) current.get("granted") < allowance) {
            store.update("insert into credit_balances (tenant,tenant_owner,period_start) values (?,?,?) on conflict (tenant) do nothing",
                    context.tenant(), context.owner(), month);
            current = lock(context.tenant());
            int granted = (Integer) current.get("granted");
            if (!month.equals(current.get("periodStart"))) {
                int left = (Integer) current.get("balance");
                if (left != 0) current = change(context, "EXPIRE", -left, null);
                granted = 0;
            }
            if (allowance > granted) current = change(context, "GRANT", allowance - granted, null);
            store.update("update credit_balances set period_start=?,granted=greatest(?,?) where tenant=?", month, granted, allowance, context.tenant());
            current = store.require("select * from credit_balances where tenant=?", context.tenant());
        }
        return view(current);
    }

    /** One entry for each answer of the provider. Repeating the same step changes nothing. */
    int charge(Scope.Context context, UUID message, int step, AssistantSettings.Choice choice, ModelProvider.Usage usage) {
        int credits = choice.ownKey() ? (step == 0 ? ownKeyCredits : 0) : price(choice, usage);
        if (credits == 0) return 0;
        lock(context.tenant());
        if (store.row("select 1 from credit_entries where message_id=? and step=?", message, step) != null) return 0;
        change(context, "USAGE", -credits, new Consumption(message, step, choice, usage));
        return credits;
    }

    private int price(AssistantSettings.Choice choice, ModelProvider.Usage usage) {
        var model = store.require("select input_price,cached_price,output_price from ai_models where provider=? and model=?", choice.provider().name(), choice.model());
        long plain = Math.max(0, usage.input() - usage.cached() - usage.written());
        var cost = SqlStore.decimal(model, "inputPrice").multiply(new BigDecimal(plain))
                .add(SqlStore.decimal(model, "inputPrice").multiply(CACHE_WRITE).multiply(new BigDecimal(usage.written())))
                .add(SqlStore.decimal(model, "cachedPrice").multiply(new BigDecimal(usage.cached())))
                .add(SqlStore.decimal(model, "outputPrice").multiply(new BigDecimal(usage.output())));
        return Math.max(1, cost.multiply(CREDITS_PER_DOLLAR).divide(MILLION, 0, RoundingMode.CEILING).intValueExact());
    }

    private Map<String, Object> change(Scope.Context context, String kind, int credits, Consumption use) {
        var row = store.require("update credit_balances set balance=balance+?,version=version+1,updated_at=now() where tenant=? returning *",
                credits, context.tenant());
        store.update("""
                insert into credit_entries (tenant,tenant_owner,kind,credits,balance_after,workspace_id,user_id,message_id,step,provider,model,own_key,
                    input_tokens,cached_tokens,output_tokens) values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, context.tenant(), context.owner(), kind, credits, row.get("balance"), use == null ? null : context.workspaceId(),
                use == null ? null : context.userId(), use == null ? null : use.message, use == null ? null : use.step,
                use == null ? null : use.choice.provider().name(), use == null ? null : use.choice.model(), use == null ? null : use.choice.ownKey(),
                use == null ? null : use.usage.input(), use == null ? null : use.usage.cached(), use == null ? null : use.usage.output());
        realtime.publish("credits", context.tenant(), "credits.changed", context.tenant() + "." + row.get("version"), view(row));
        return row;
    }

    private Map<String, Object> lock(UUID tenant) {
        return store.require("select * from credit_balances where tenant=? for update", tenant);
    }

    private int allowance(UUID tenant) {
        var row = store.row("select s.status,p.monthly_credits from subscriptions s left join plans p on p.code=s.plan_code where s.tenant=?", tenant);
        if (!scope.billingEnabled() || row == null || "EXEMPT".equals(row.get("status"))) return exemptCredits;
        return switch ((String) row.get("status")) {
            case "TRIALING" -> trialCredits;
            case "ACTIVE" -> (Integer) row.get("monthlyCredits");
            default -> 0;
        };
    }

    private static Map<String, Object> view(Map<String, Object> row) {
        var result = new LinkedHashMap<String, Object>();
        result.put("balance", Math.max(0, (Integer) row.get("balance")));
        result.put("granted", row.get("granted"));
        result.put("renewsAt", ((LocalDate) row.get("periodStart")).plusMonths(1));
        result.put("version", row.get("version"));
        return result;
    }

    private record Consumption(UUID message, int step, AssistantSettings.Choice choice, ModelProvider.Usage usage) {
    }
}
