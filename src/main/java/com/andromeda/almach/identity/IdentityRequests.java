package com.andromeda.almach.identity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.util.UUID;

public final class IdentityRequests {
    private IdentityRequests() {
    }

    public record WorkspaceInput(@NotBlank @Size(max = 160) String legalName, @Size(max = 160) String tradeName,
                               DocumentType documentType, @Size(max = 32) String documentNumber,
                               @Pattern(regexp = "BRL") String currency, @Size(max = 64) String timezone) {
    }

    public record WorkspacePatch(@Size(max = 160) String legalName, @Size(max = 160) String tradeName,
                               DocumentType documentType, @Size(max = 32) String documentNumber,
                               @Pattern(regexp = "BRL") String currency, @Size(max = 64) String timezone,
                               @Min(0) @Max(4) Integer decimalPlaces,
                               @Pattern(regexp = "|INDIVIDUAL|LEGAL_ENTITY") String personType,
                               @Size(max = 1000) String description, @Email @Size(max = 254) String email,
                               @Size(max = 32) String phoneNumber, @Size(max = 6) String phoneCountryCode,
                               @Size(max = 500) String website, @Pattern(regexp = "|[A-Za-z]{2}") String country,
                               @Size(max = 100) String state, @Size(max = 120) String city,
                               @Size(max = 24) String postalCode, @Size(max = 160) String street,
                               @Size(max = 24) String streetNumber, @Size(max = 120) String neighborhood,
                               @Size(max = 160) String addressComplement,
                               @Size(max = 32) String stateRegistration, @Size(max = 32) String municipalRegistration,
                               @Size(max = 16) String cnae) {
    }

    public record ProfilePatch(@Size(max = 160) String displayName, @Size(max = 160) String legalName,
                               @Size(max = 160) String tradeName, @Pattern(regexp = "INDIVIDUAL|LEGAL_ENTITY") String personType,
                               DocumentType documentType, @Size(max = 50) String document, String documentCountry,
                               @Past java.time.LocalDate birthDate, @Size(max = 32) String phoneNumber,
                               @Size(max = 6) String phoneCountryCode, String country, @Size(max = 100) String state,
                               @Size(max = 120) String city, @Size(max = 24) String postalCode, @Size(max = 160) String street,
                               @Size(max = 24) String streetNumber, @Size(max = 120) String neighborhood,
                               @Size(max = 160) String addressComplement) {
    }

    public record Register(@NotBlank @Size(max = 160) String fullName,
                           @NotBlank @Email @Size(max = 254) String email,
                           @NotBlank @Size(min = 10, max = 72) String password,
                           @NotNull @Valid WorkspaceInput workspace) {
    }

    public record Login(@Size(max = 96) String accountSlug,
                        @NotBlank @Email @Size(max = 254) String email,
                        @NotBlank @Size(max = 72) String password) {
    }

    public record SelectAccount(@NotBlank @Size(max = 96) String selectionToken, @NotNull UUID accountId) {
    }

    public record Refresh(@NotBlank @Size(max = 96) String accountSlug,
                          @NotBlank @Size(max = 96) String refreshToken) {
    }

    public record Logout(@Size(max = 96) String refreshToken) {
    }

    public record EmailAction(@Size(max = 96) String accountSlug,
                              @NotBlank @Email @Size(max = 254) String email) {
    }

    public record Verify(@Size(max = 96) String accountSlug, @NotBlank @Size(max = 96) String token) {
    }

    public record Reset(@Size(max = 96) String accountSlug, @NotBlank @Size(max = 96) String token,
                        @NotBlank @Size(min = 10, max = 72) String password) {
    }

    public record Invite(@NotBlank @Email @Size(max = 254) String email, @NotNull UUID workspaceId,
                         @NotBlank @Pattern(regexp = "ADMIN|FINANCE|SALES|VIEWER") String role) {
    }

    public record Accept(@NotBlank @Size(max = 96) String accountSlug, @NotBlank @Size(max = 96) String token,
                         @Size(max = 160) String fullName, @NotBlank @Size(min = 10, max = 72) String password) {
    }

    public record MembershipPatch(@Pattern(regexp = "ADMIN|FINANCE|SALES|VIEWER") String role,
                                  @Pattern(regexp = "ACTIVE|REVOKED") String status) {
    }
}
