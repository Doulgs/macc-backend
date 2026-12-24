package com.andromeda.almach.identity;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.util.UUID;

public final class IdentityRequests {
    private IdentityRequests() {
    }

    public record WorkspaceInput(@NotBlank @Size(max = 160) String legalName, @Size(max = 160) String tradeName,
                               DocumentType documentType, @Size(max = 32) String documentNumber,
                               @Pattern(regexp = "BRL") String currency, @Size(max = 64) String timezone,
                               @Valid WorkspacePatch profile) {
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
                               @Size(max = 16) String cnae,
                               @Pattern(regexp = "|SIMPLES_NACIONAL|SIMPLES_EXCESS|REGULAR|MEI") String taxRegime,
                               @Pattern(regexp = "|[1-5][0-9]{6}", message = "Informe o código IBGE com sete dígitos.") String cityCode) {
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

    /** Publication date of the accepted text. */
    static final String TERMS_VERSION = "20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])";

    public record Register(@NotBlank @Size(max = 160) String fullName,
                           @NotBlank @Email @Size(max = 254) String email,
                           @NotBlank @Size(min = 10, max = 72) String password,
                           @NotNull @Valid WorkspaceInput workspace,
                           @NotNull @Pattern(regexp = TERMS_VERSION, message = "Aceite os termos de uso para continuar.") String termsVersion) {
    }

    public record Login(@Size(max = 96) String accountSlug,
                        @NotBlank @Email @Size(max = 254) String email,
                        @NotBlank @Size(max = 72) String password) {
    }

    public record Google(@NotBlank @Size(max = 2048) String code, @NotBlank @Size(max = 128) String codeVerifier,
                         @NotBlank @Size(max = 128) String nonce) {
    }

    public record GoogleRegister(@NotBlank @Size(max = 4096) String signupToken, @NotBlank @Size(max = 160) String fullName,
                                 @NotNull @Valid WorkspaceInput workspace,
                                 @NotNull @Pattern(regexp = TERMS_VERSION, message = "Aceite os termos de uso para continuar.") String termsVersion) {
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
                         @Size(max = 160) String fullName, @NotBlank @Size(min = 10, max = 72) String password,
                         @NotNull @Pattern(regexp = TERMS_VERSION, message = "Aceite os termos de uso para continuar.") String termsVersion) {
    }

    public record MembershipPatch(@Pattern(regexp = "ADMIN|FINANCE|SALES|VIEWER") String role,
                                  @Pattern(regexp = "ACTIVE|REVOKED") String status) {
    }
}
