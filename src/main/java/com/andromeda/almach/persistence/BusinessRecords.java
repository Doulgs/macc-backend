package com.andromeda.almach.persistence;

import com.andromeda.almach.shared.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

/**
 * Validates the common record contract for Flyway-managed domain tables.
 * Writes stay in the scoped SQL services, where composite foreign keys,
 * explicit domain commands and transaction-local RLS are enforced.
 */
public final class BusinessRecords {
    private BusinessRecords() {
    }

    @Entity
    @Immutable
    @Table(name = "whitelabels")
    public static class WhitelabelsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "accounts")
    public static class AccountsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "users")
    public static class UsersRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "companies")
    public static class CompaniesRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "accounts_users")
    public static class AccountsUsersRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "users_companies")
    public static class UsersCompaniesRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "features")
    public static class FeaturesRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "account_features")
    public static class AccountFeaturesRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "invitations")
    public static class InvitationsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "refresh_sessions")
    public static class RefreshSessionsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "password_reset_tokens")
    public static class PasswordResetTokensRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "email_verification_tokens")
    public static class EmailVerificationTokensRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "audit_logs")
    public static class AuditLogsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "idempotency_keys")
    public static class IdempotencyKeysRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "outbox_events")
    public static class OutboxEventsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "notification_events")
    public static class NotificationEventsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "financial_accounts")
    public static class FinancialAccountsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "financial_categories")
    public static class FinancialCategoriesRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "financial_transactions")
    public static class FinancialTransactionsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "financial_movements")
    public static class FinancialMovementsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "transfers")
    public static class TransfersRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "payables")
    public static class PayablesRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "receivables")
    public static class ReceivablesRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "payments")
    public static class PaymentsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "customers")
    public static class CustomersRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "catalog_items")
    public static class CatalogItemsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "sales")
    public static class SalesRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "sale_items")
    public static class SaleItemsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "sale_installments")
    public static class SaleInstallmentsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "budgets")
    public static class BudgetsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "budget_lines")
    public static class BudgetLinesRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "budget_approvals")
    public static class BudgetApprovalsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "workflows")
    public static class WorkflowsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "workflow_versions")
    public static class WorkflowVersionsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "workflow_runs")
    public static class WorkflowRunsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "workflow_source_events")
    public static class WorkflowSourceEventsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "whitelabel_domains")
    public static class WhitelabelDomainsRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "platform_mfa_state")
    public static class PlatformMfaStateRecord extends BaseEntity {
    }

    @Entity
    @Immutable
    @Table(name = "platform_grants")
    public static class PlatformGrantsRecord extends BaseEntity {
    }
}
