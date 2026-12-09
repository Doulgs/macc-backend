package com.andromeda.almach.identity;

import com.andromeda.almach.shared.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

@Service
class TeamService {
    private final SqlStore store;
    private final Scope scope;
    private final AuthService auth;
    private final CompanyService companies;
    private final EmailOutbox mail;
    private final Audit audit;
    private final String frontend;
    private final TrustedBrand brand;

    TeamService(SqlStore store, Scope scope, AuthService auth, CompanyService companies, EmailOutbox mail, Audit audit, TrustedBrand brand,
                @Value("${almach.frontend-url}") String frontend) {
        this.store = store;
        this.scope = scope;
        this.auth = auth;
        this.companies = companies;
        this.mail = mail;
        this.audit = audit;
        this.brand = brand;
        this.frontend = frontend.replaceAll("/+$", "");
    }

    @Transactional(readOnly = true)
    PageResponse<Map<String, Object>> list(int page, int size) {
        long offset = PageResponse.offset(page, size);
        var context = scope.company("users.read", null);
        long count = store.scalar("select count(*) from users_companies where tenant=? and company_id=?",
                Long.class, context.tenant(), context.companyId());
        var rows = store.rows("""
                select m.id,m.user_id,u.full_name,u.email,m.company_role as role,m.status
                from users_companies m join users u on u.id=m.user_id
                where m.tenant=? and m.company_id=? order by u.full_name,m.id limit ? offset ?
                """, context.tenant(), context.companyId(), size, offset);
        return PageResponse.of(rows, page, size, count);
    }

    @Transactional
    Map<String, Object> update(UUID id, IdentityRequests.MembershipPatch input) {
        var context = scope.company("users.manage", null);
        var target = store.require("""
                select m.user_id,au.membership_role from users_companies m join accounts_users au on au.user_id=m.user_id
                where m.tenant=? and m.company_id=? and m.id=? for update of m
                """, context.tenant(), context.companyId(), id);
        if (context.userId().equals(target.get("userId")) || "OWNER".equals(target.get("membershipRole"))) {
            throw ApiError.forbidden();
        }
        store.update("""
                update users_companies set company_role=coalesce(?,company_role),status=coalesce(?,status),updated_at=now()
                where tenant=? and company_id=? and id=?
                """, input.role(), input.status(), context.tenant(), context.companyId(), id);
        audit.record(context, "UPDATE", "COMPANY_MEMBERSHIP", id);
        return store.require("""
                select m.id,m.user_id,u.full_name,u.email,m.company_role as role,m.status
                from users_companies m join users u on u.id=m.user_id
                where m.tenant=? and m.company_id=? and m.id=?
                """, context.tenant(), context.companyId(), id);
    }

    @Transactional
    Map<String, Object> invite(IdentityRequests.Invite input, HttpServletRequest request) {
        var context = scope.company("users.invite", null);
        scope.validateCompany(context, input.companyId());
        var account = store.require("select slug from accounts where id=? for update", context.tenant());
        String email = AuthService.normalizedEmail(input.email());
        if (store.row("""
                select m.id from users_companies m join users u on u.id=m.user_id
                where m.tenant=? and m.company_id=? and u.normalized_email=? and m.status='ACTIVE'
                """, context.tenant(), context.companyId(), email) != null) {
            throw ApiError.conflict("Este usuário já faz parte da empresa.");
        }
        store.update("""
                update invitations set revoked_at=now(),updated_at=now()
                where tenant=? and company_id=? and email=? and accepted_at is null and revoked_at is null
                """, context.tenant(), context.companyId(), email);
        String raw = Tokens.generate();
        Instant expires = Instant.now().plus(7, ChronoUnit.DAYS);
        var invitation = store.insert("invitations", context, "account_id", context.tenant(), "email", email,
                "role", input.role(), "token_hash", Tokens.hash(raw), "expires_at", expires, "invited_by", context.userId());
        UUID id = (UUID) invitation.get("id");
        String url = brand.frontendOrigin(request, frontend) + "/aceitar-convite/" + raw + "?workspace=" + account.get("slug");
        mail.enqueue(context.tenant(), context.owner(), "INVITATION", id, email, "Convite para uma empresa no HourTech", url);
        audit.record(context, "INVITE", "COMPANY_MEMBERSHIP", id);
        return Map.of("id", id, "email", email, "companyId", context.companyId(), "role", input.role(),
                "expiresAt", expires, "inviteUrl", url);
    }

    @Transactional
    AuthService.Session accept(IdentityRequests.Accept input, HttpServletRequest request) {
        var workspace = auth.find(input.workspaceSlug(), request);
        if (workspace == null) throw ApiError.bad("Convite expirado ou inválido.");
        store.require("select id from accounts where id=? for update", workspace.id());
        var invitation = store.row("""
                select i.id,i.company_id,i.email,i.role from invitations i join companies c on c.id=i.company_id
                where i.tenant=? and i.token_hash=? and i.accepted_at is null and i.revoked_at is null
                  and i.expires_at>now() and c.status='ACTIVE' for update of i
                """, workspace.id(), Tokens.hash(input.token()));
        if (invitation == null) throw ApiError.bad("Convite expirado ou inválido.");
        String email = (String) invitation.get("email");
        var user = store.row("""
                select u.id,u.password_hash,u.session_version,u.status,m.status as membership_status
                from users u join accounts_users m on m.user_id=u.id where u.tenant=? and u.normalized_email=?
                """, workspace.id(), email);
        UUID company = (UUID) invitation.get("companyId");
        if (user == null) {
            if (input.fullName() == null || input.fullName().isBlank()) throw ApiError.bad("Informe seu nome.");
            AuthService.validatePassword(input.password());
            var context = new Scope.Context(workspace.id(), workspace.owner(), null, company, null, null);
            companies.verifyLimit(context, "MULTI_COMPANY", "maxSeats",
                    "select count(*) from accounts_users where tenant=? and status='ACTIVE'");
            user = auth.createUser(workspace, input.fullName(), email, input.password(), "MEMBER", true);
        } else {
            if (!"ACTIVE".equals(user.get("status")) || !"ACTIVE".equals(user.get("membershipStatus"))
                    || !auth.validPassword(input.password(), user.get("passwordHash").toString()))
                throw ApiError.unauthorized();
            store.update("update users set email_verified_at=coalesce(email_verified_at,now()),updated_at=now() where tenant=? and id=?",
                    workspace.id(), user.get("id"));
        }
        store.update("""
                insert into users_companies (tenant,tenant_owner,company_id,user_id,company_role) values (?,?,?,?,?)
                on conflict (tenant,user_id,company_id) do update set
                    company_role=excluded.company_role,status='ACTIVE',updated_at=now()
                where users_companies.status='REVOKED'
                """, workspace.id(), workspace.owner(), company, user.get("id"), invitation.get("role"));
        store.update("update invitations set accepted_at=now(),updated_at=now() where tenant=? and id=?",
                workspace.id(), invitation.get("id"));
        audit.record(new Scope.Context(workspace.id(), workspace.owner(), (UUID) user.get("id"), company,
                (String) invitation.get("role"), null), "ACCEPT", "INVITATION", (UUID) invitation.get("id"));
        return auth.issueForInvite(workspace, user, company);
    }
}
