package com.andromeda.almach.billing;

import com.andromeda.almach.identity.EmailOutbox;
import com.andromeda.almach.shared.Scope;
import com.andromeda.almach.shared.SqlStore;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/** Tells the account owner, by e-mail, two days before the trial ends and when it ends. */
@Component
class TrialNotices {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy").withZone(ZoneId.of("America/Sao_Paulo"));
    private final SqlStore store;
    private final Scope scope;
    private final EmailOutbox mail;
    private final TransactionTemplate transaction;
    private final String frontend;

    TrialNotices(SqlStore store, Scope scope, EmailOutbox mail, PlatformTransactionManager manager,
                 @Value("${almach.frontend-url}") String frontend) {
        this.store = store;
        this.scope = scope;
        this.mail = mail;
        this.transaction = new TransactionTemplate(manager);
        this.frontend = frontend.replaceAll("/+$", "");
    }

    @Scheduled(initialDelayString = "${ALMACH_TRIAL_INITIAL_DELAY_MS:90000}", fixedDelayString = "${ALMACH_TRIAL_DELAY_MS:1800000}")
    void run() {
        if (!scope.billingEnabled()) return;
        for (var target : store.rows("select * from almach_trial_notices()")) {
            UUID tenant = (UUID) target.get("tenant");
            try {
                transaction.executeWithoutResult(status -> notify(tenant, (UUID) target.get("tenantOwner")));
            } catch (RuntimeException failure) {
                LoggerFactory.getLogger(TrialNotices.class).warn("Trial notice failed tenant={} error={}",
                        tenant, failure.getClass().getSimpleName());
            }
        }
    }

    private void notify(UUID tenant, UUID owner) {
        scope.bind(tenant, owner, null);
        var subscription = store.row("""
                select id,trial_ends_at,trial_notice from subscriptions where tenant=? and status='TRIALING' for update skip locked
                """, tenant);
        if (subscription == null) return;
        Instant ends = (Instant) subscription.get("trialEndsAt");
        String notice = ends.isAfter(Instant.now()) ? "ENDING" : "ENDED";
        if (notice.equals(subscription.get("trialNotice"))) return;
        store.update("update subscriptions set trial_notice=?,updated_at=now() where tenant=?", notice, tenant);
        boolean ended = notice.equals("ENDED");
        String subject = ended ? "Seu período de teste no HourTech terminou" : "Seu período de teste no HourTech está terminando";
        String text = ended
                ? "O período de teste terminou em " + DATE.format(ends) + ". Seus dados continuam guardados e você pode consultar e exportar tudo. Para voltar a lançar, escolha um plano:"
                : "O período de teste termina em " + DATE.format(ends) + ". Depois disso, a conta fica somente para leitura até você escolher um plano. Nada é cobrado sem a sua assinatura. Veja os planos:";
        // An address nobody confirmed may belong to someone else.
        for (var recipient : store.rows("""
                select u.email from users u join accounts_users m on m.user_id=u.id
                where m.tenant=? and m.membership_role='OWNER' and m.status='ACTIVE' and u.status='ACTIVE' and u.email_verified_at is not null
                """, tenant)) {
            mail.enqueue(tenant, owner, "SUBSCRIPTION", (UUID) subscription.get("id"), (String) recipient.get("email"),
                    subject, text, frontend + "/configuracoes/plano");
        }
    }
}
