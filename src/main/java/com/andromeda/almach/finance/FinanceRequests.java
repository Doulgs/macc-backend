package com.andromeda.almach.finance;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.UUID;

final class FinanceRequests {
    private FinanceRequests() {
    }

    record Account(@NotBlank @Size(max = 160) String name,
                   @NotBlank @Pattern(regexp = "BANK|CHECKING|SAVINGS|CASH|WALLET|CREDIT|CREDIT_CARD|INVESTMENT|OTHER") String type,
                   @Pattern(regexp = "BRL") String currency, @Size(max = 160) String institution, String initialBalance,
                   LocalDate openingDate, UUID workspaceId) {
    }

    record AccountPatch(@Size(max = 160) String name,
                        @Pattern(regexp = "BANK|CHECKING|SAVINGS|CASH|WALLET|CREDIT|CREDIT_CARD|INVESTMENT|OTHER") String type,
                        @Size(max = 160) String institution,
                        @Pattern(regexp = "ACTIVE|ARCHIVED") String status) {
    }

    record Category(@NotBlank @Size(max = 120) String name, @NotBlank @Pattern(regexp = "INCOME|EXPENSE") String kind,
                    UUID parentId, UUID workspaceId) {
    }

    record CategoryPatch(@Size(max = 120) String name, @Pattern(regexp = "INCOME|EXPENSE") String kind,
                         UUID parentId, @Pattern(regexp = "ACTIVE|ARCHIVED") String status) {
    }

    record Entry(@NotNull UUID financialAccountId, UUID categoryId,
                 @NotBlank @Pattern(regexp = "INCOME|EXPENSE|ADJUSTMENT") String type,
                 @NotBlank @Size(max = 240) String description, @NotBlank String amount,
                 @Pattern(regexp = "BRL") String currency, @NotNull LocalDate effectiveDate,
                 @Pattern(regexp = "DRAFT|SCHEDULED|CONFIRMED") String status, UUID workspaceId) {
    }

    record EntryPatch(UUID financialAccountId, UUID categoryId, @Size(max = 240) String description,
                      String amount, LocalDate effectiveDate, @Pattern(regexp = "DRAFT|SCHEDULED") String status) {
    }

    record Transfer(@NotNull UUID sourceAccountId, @NotNull UUID destinationAccountId,
                    @NotBlank String amount, @NotNull LocalDate effectiveDate,
                    @Size(max = 240) String description, UUID workspaceId) {
    }

    record Obligation(@Size(max = 160) String supplierName, UUID customerId,
                      @NotBlank @Size(max = 240) String description, String originalAmount, String amount,
                      @NotNull LocalDate dueDate, UUID categoryId, UUID workspaceId) {
    }

    record ObligationPatch(@Size(max = 160) String supplierName, UUID customerId,
                           @Size(max = 240) String description, LocalDate dueDate, UUID categoryId) {
    }

    record Payment(@NotNull UUID financialAccountId, @NotBlank String amount, @Size(max = 50) String paidAt,
                   UUID workspaceId) {
    }

    record Reverse(@Size(max = 240) String reason, LocalDate effectiveDate) {
    }
}
