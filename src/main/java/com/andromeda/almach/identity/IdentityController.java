package com.andromeda.almach.identity;

import com.andromeda.almach.shared.TrustedBrand;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

import static com.andromeda.almach.identity.IdentityRequests.*;

@RestController
@RequestMapping("/api/v1")
class IdentityController {
    private final AuthService auth;
    private final WorkspaceService workspaces;
    private final TeamService team;
    private final AuthRateLimit limits;
    private final TrustedBrand brand;
    private final GoogleSignIn google;

    IdentityController(AuthService auth, WorkspaceService workspaces, TeamService team, AuthRateLimit limits, TrustedBrand brand,
                       GoogleSignIn google) {
        this.google = google;
        this.auth = auth;
        this.workspaces = workspaces;
        this.team = team;
        this.limits = limits;
        this.brand = brand;
    }

    @GetMapping("/public/branding")
    Map<String, Object> branding(HttpServletRequest request) {
        var result = brand.resolve(request);
        result.remove("id");
        result.put("loginOptions", google.enabled() ? Map.of("accountSlugRequired", false, "google", google.options())
                : Map.of("accountSlugRequired", false));
        return result;
    }

    @PostMapping("/auth/register")
    @ResponseStatus(HttpStatus.CREATED)
    AuthService.Session register(@Valid @RequestBody Register body, HttpServletRequest request,
                                 @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        limits.take(request, "register", AuthService.normalizedEmail(body.email()), 3);
        return auth.register(body, request, key);
    }

    @PostMapping("/auth/login")
    Object login(@Valid @RequestBody Login body, HttpServletRequest request) {
        limits.take(request, "login", AuthService.normalizedEmail(body.email()), 8);
        var result = auth.login(body, request);
        return result.session() != null ? result.session() : result;
    }

    @PostMapping("/auth/google")
    Object google(@Valid @RequestBody Google body, HttpServletRequest request) {
        limits.take(request, "google", null, 8);
        // Google is called before the transaction, so a slow reply does not hold a database connection.
        var person = google.authenticate(body.code(), body.codeVerifier(), body.nonce(), auth.googleRedirectUri(request));
        return auth.google(person, request);
    }

    @PostMapping("/auth/google/register")
    @ResponseStatus(HttpStatus.CREATED)
    AuthService.Session registerWithGoogle(@Valid @RequestBody GoogleRegister body, HttpServletRequest request) {
        limits.take(request, "register", body.signupToken(), 5);
        return auth.registerWithGoogle(body, request);
    }

    @PostMapping("/auth/select-account")
    AuthService.Session selectAccount(@Valid @RequestBody SelectAccount body, HttpServletRequest request) {
        limits.take(request, "select-account", body.selectionToken(), 8);
        return auth.selectAccount(body, request);
    }

    @PostMapping("/auth/refresh")
    AuthService.Session refresh(@Valid @RequestBody Refresh body, HttpServletRequest request) {
        limits.take(request, "refresh", body.refreshToken(), 10);
        return auth.refresh(body, request);
    }

    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@Valid @RequestBody(required = false) Logout body) {
        auth.logout(body);
    }

    @GetMapping("/auth/me")
    Map<String, Object> me() {
        return auth.me();
    }

    @PatchMapping("/auth/profile")
    Map<String, Object> updateProfile(@Valid @RequestBody ProfilePatch body) {
        return auth.updateProfile(body);
    }

    @PostMapping("/auth/forgot-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void forgot(@Valid @RequestBody EmailAction body, HttpServletRequest request) {
        limits.take(request, "forgot", AuthService.normalizedEmail(body.email()), 3);
        auth.requestEmail(body, request, true);
    }

    @PostMapping("/auth/resend-verification")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void resend(@Valid @RequestBody EmailAction body, HttpServletRequest request) {
        limits.take(request, "resend", AuthService.normalizedEmail(body.email()), 3);
        auth.requestEmail(body, request, false);
    }

    @PostMapping("/auth/reset-password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reset(@Valid @RequestBody Reset body, HttpServletRequest request) {
        limits.take(request, "reset", body.token(), 5);
        auth.reset(body, request);
    }

    @PostMapping("/auth/verify-email")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void verify(@Valid @RequestBody Verify body, HttpServletRequest request) {
        limits.take(request, "verify", body.token(), 5);
        auth.verify(body, request);
    }

    @GetMapping("/workspaces")
    Object workspaces(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return workspaces.list(page, size);
    }

    @PostMapping("/workspaces")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> createWorkspace(@Valid @RequestBody WorkspaceInput input) {
        return workspaces.create(input);
    }

    @GetMapping("/workspaces/{id}")
    Map<String, Object> getWorkspace(@PathVariable UUID id) {
        return workspaces.detail(id);
    }

    @PatchMapping("/workspaces/{id}")
    Map<String, Object> patchWorkspace(@PathVariable UUID id, @Valid @RequestBody WorkspacePatch input) {
        return workspaces.update(id, input);
    }

    @DeleteMapping("/workspaces/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteWorkspace(@PathVariable UUID id) {
        workspaces.delete(id);
    }

    @GetMapping({"/users", "/memberships"})
    Object memberships(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return team.list(page, size);
    }

    @PatchMapping("/memberships/{id}")
    Map<String, Object> patchMembership(@PathVariable UUID id, @Valid @RequestBody MembershipPatch input) {
        return team.update(id, input);
    }

    @PostMapping({"/invitations", "/users"})
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> invite(@Valid @RequestBody Invite input, HttpServletRequest request) {
        limits.take(request, "invite", AuthService.normalizedEmail(input.email()), 5);
        return team.invite(input, request);
    }

    @PostMapping("/invitations/accept")
    AuthService.Session accept(@Valid @RequestBody Accept input, HttpServletRequest request) {
        limits.take(request, "accept", input.token(), 8);
        return team.accept(input, request);
    }
}
