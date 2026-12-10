package com.andromeda.almach.identity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.util.UUID;

public final class IdentityRequests {
    private IdentityRequests() {
    }

    public record CompanyInput(@NotBlank @Size(max = 160) String legalName, @Size(max = 160) String tradeName,
                               @Size(max = 16) String documentType, @Size(max = 32) String documentNumber,
                               @Pattern(regexp = "BRL") String currency, @Size(max = 64) String timezone) {
    }

    public record CompanyPatch(@Size(max = 160) String legalName, @Size(max = 160) String tradeName,
                               @Size(max = 16) String documentType, @Size(max = 32) String documentNumber,
                               @Pattern(regexp = "BRL") String currency, @Size(max = 64) String timezone) {
    }

    public record Register(@NotBlank @Size(max = 160) String fullName,
                           @NotBlank @Email @Size(max = 254) String email,
                           @NotBlank @Size(min = 10, max = 72) String password,
                           @NotNull @Valid CompanyInput company) {
    }

    public record Login(@Size(max = 96) String workspaceSlug,
                        @NotBlank @Email @Size(max = 254) String email,
                        @NotBlank @Size(max = 72) String password) {
    }

    public record SelectAccount(@NotBlank @Size(max = 96) String selectionToken, @NotNull UUID accountId) {
    }

    public record Refresh(@NotBlank @Size(max = 96) String workspaceSlug,
                          @NotBlank @Size(max = 96) String refreshToken) {
    }

    public record Logout(@Size(max = 96) String refreshToken) {
    }

    public record EmailAction(@NotBlank @Size(max = 96) String workspaceSlug,
                              @NotBlank @Email @Size(max = 254) String email) {
    }

    public record Verify(@NotBlank @Size(max = 96) String workspaceSlug, @NotBlank @Size(max = 96) String token) {
    }

    public record Reset(@NotBlank @Size(max = 96) String workspaceSlug, @NotBlank @Size(max = 96) String token,
                        @NotBlank @Size(min = 10, max = 72) String password) {
    }

    public record Invite(@NotBlank @Email @Size(max = 254) String email, @NotNull UUID companyId,
                         @NotBlank @Pattern(regexp = "ADMIN|FINANCE|SALES|VIEWER") String role) {
    }

    public record Accept(@NotBlank @Size(max = 96) String workspaceSlug, @NotBlank @Size(max = 96) String token,
                         @Size(max = 160) String fullName, @NotBlank @Size(min = 10, max = 72) String password) {
    }

    public record MembershipPatch(@Pattern(regexp = "ADMIN|FINANCE|SALES|VIEWER") String role,
                                  @Pattern(regexp = "ACTIVE|REVOKED") String status) {
    }
}
