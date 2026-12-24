package com.andromeda.almach.identity;

import com.andromeda.almach.realtime.Realtime;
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
    private final WorkspaceService workspaces;
    private final EmailOutbox mail;
    private final Audit audit;
    private final String frontend;
    private final TrustedBrand brand;
    private final Realtime realtime;

    TeamService(SqlStore store, Scope scope, AuthService auth, WorkspaceService workspaces, EmailOutbox mail, Audit audit, TrustedBrand brand, Realtime realtime,
                @Value("${almach.frontend-url}") String frontend) {
        this.store = store;
        this.scope = scope;
        this.auth = auth;
        this.workspaces = workspaces;
        this.mail = mail;
        this.audit = audit;
        this.brand = brand;
        this.realtime = realtime;
        this.frontend = frontend.replaceAll("/+$", "");
    }

    @Transactional(readOnly = true)
    PageResponse<Map<String, Object>> list(int page, int size) {
        long offset = PageResponse.offset(page, size);
        var context = scope.workspace("users.read", null);
        long count = store.scalar("select count(*) from workspace_members where tenant=? and workspace_id=?",
                Long.class, context.tenant(), context.workspaceId());
        var rows = store.rows("""
                select m.id,m.user_id,u.full_name,u.email,m.workspace_role as role,m.status
                from workspace_members m join users u on u.id=m.user_id
                where m.tenant=? and m.workspace_id=? order by u.full_name,m.id limit ? offset ?
                """, context.tenant(), context.workspaceId(), size, offset);
        return PageResponse.of(rows, page, size, count);
    }

    @Transactional
    Map<String, Object> update(UUID id, IdentityRequests.MembershipPatch input) {
        var context = scope.workspace("users.manage", null);
        store.require("select id from accounts where id=? for update", context.tenant());
        var target = store.require("""
                select m.user_id,m.workspace_role,au.membership_role from workspace_members m join accounts_users au on au.user_id=m.user_id
                where m.tenant=? and m.workspace_id=? and m.id=? for update of m
                """, context.tenant(), context.workspaceId(), id);
        if (context.userId().equals(target.get("userId")) || "OWNER".equals(target.get("membershipRole")) || "OWNER".equals(target.get("workspaceRole"))) {
            throw ApiError.forbidden();
        }
        if ("ACTIVE".equals(input.status())) verifySeat(context, (UUID) target.get("userId"));
        store.update("""
                update workspace_members set workspace_role=coalesce(?,workspace_role),status=coalesce(?,status),updated_at=now()
                where tenant=? and workspace_id=? and id=?
                """, input.role(), input.status(), context.tenant(), context.workspaceId(), id);
        audit.record(context, "UPDATE", "WORKSPACE_MEMBERSHIP", id);
        realtime.disconnect((UUID) target.get("userId"));
        return store.require("""
                select m.id,m.user_id,u.full_name,u.email,m.workspace_role as role,m.status
                from workspace_members m join users u on u.id=m.user_id
                where m.tenant=? and m.workspace_id=? and m.id=?
                """, context.tenant(), context.workspaceId(), id);
    }

    @Transactional
    Map<String, Object> invite(IdentityRequests.Invite input, HttpServletRequest request) {
        var context = scope.workspace("users.invite", null);
        scope.validateWorkspace(context, input.workspaceId());
        var account = store.require("select slug from accounts where id=? for update", context.tenant());
        String email = AuthService.normalizedEmail(input.email());
        if (store.row("""
                select m.id from workspace_members m join users u on u.id=m.user_id
                where m.tenant=? and m.workspace_id=? and u.normalized_email=? and m.status='ACTIVE'
                """, context.tenant(), context.workspaceId(), email) != null) {
            throw ApiError.conflict("Este usuário já faz parte da empresa.");
        }
        store.update("""
                update invitations set revoked_at=now(),updated_at=now()
                where tenant=? and workspace_id=? and email=? and accepted_at is null and revoked_at is null
                """, context.tenant(), context.workspaceId(), email);
        String raw = Tokens.generate();
        Instant expires = Instant.now().plus(7, ChronoUnit.DAYS);
        var invitation = store.insert("invitations", context, "account_id", context.tenant(), "email", email,
                "role", input.role(), "token_hash", Tokens.hash(raw), "expires_at", expires, "invited_by", context.userId());
        UUID id = (UUID) invitation.get("id");
        String url = brand.frontendOrigin(request, frontend) + "/aceitar-convite/" + raw + "?workspace=" + account.get("slug");
        mail.enqueue(context.tenant(), context.owner(), "INVITATION", id, email, "Convite para uma empresa no HourTech", url);
        audit.record(context, "INVITE", "WORKSPACE_MEMBERSHIP", id);
        return Map.of("id", id, "email", email, "workspaceId", context.workspaceId(), "role", input.role(),
                "expiresAt", expires, "inviteUrl", url);
    }

    @Transactional
    AuthService.Session accept(IdentityRequests.Accept input, HttpServletRequest request) {
        var workspace = auth.find(input.accountSlug(), request);
        if (workspace == null) throw ApiError.bad("Convite expirado ou inválido.");
        store.require("select id from accounts where id=? for update", workspace.id());
        var invitation = store.row("""
                select i.id,i.workspace_id,i.email,i.role from invitations i join workspaces c on c.id=i.workspace_id
                where i.tenant=? and i.token_hash=? and i.accepted_at is null and i.revoked_at is null
                  and i.expires_at>now() and c.status='ACTIVE' for update of i
                """, workspace.id(), Tokens.hash(input.token()));
        if (invitation == null) throw ApiError.bad("Convite expirado ou inválido.");
        String email = (String) invitation.get("email");
        var user = store.row("""
                select u.id,u.session_version,u.status,m.status as membership_status
                from users u join accounts_users m on m.user_id=u.id
                where m.tenant=? and u.normalized_email=?
                """, workspace.id(), email);
        UUID workspaceId = (UUID) invitation.get("workspaceId");
        var seatContext = new Scope.Context(workspace.id(), workspace.owner(), null, workspaceId, null, null);
        if (user == null) {
            verifySeat(seatContext, null);
            user = auth.identifyOrCreate(input.fullName(), email, input.password(), true);
            auth.linkAccount(workspace, (UUID) user.get("id"), "MEMBER");
        } else if (!"ACTIVE".equals(user.get("status")) || !"ACTIVE".equals(user.get("membershipStatus"))
                || !auth.validPassword(input.password(), (UUID) user.get("id"))) {
            throw ApiError.unauthorized();
        } else {
            verifySeat(seatContext, (UUID) user.get("id"));
        }
        store.update("""
                insert into workspace_members (tenant,tenant_owner,workspace_id,user_id,workspace_role) values (?,?,?,?,?)
                on conflict (tenant,user_id,workspace_id) do update set
                    workspace_role=excluded.workspace_role,status='ACTIVE',updated_at=now()
                where workspace_members.status='REVOKED'
                """, workspace.id(), workspace.owner(), workspaceId, user.get("id"), invitation.get("role"));
        auth.acceptTerms(workspace, (UUID) user.get("id"), input.termsVersion());
        store.update("update invitations set accepted_at=now(),updated_at=now() where tenant=? and id=?",
                workspace.id(), invitation.get("id"));
        audit.record(new Scope.Context(workspace.id(), workspace.owner(), (UUID) user.get("id"), workspaceId,
                (String) invitation.get("role"), null), "ACCEPT", "INVITATION", (UUID) invitation.get("id"));
        return auth.issueForInvite(workspace, user, workspaceId);
    }

    /** A seat is a person with access to at least one workspace. Callers hold the account row lock. */
    private void verifySeat(Scope.Context context, UUID userId) {
        if (userId != null && store.row("""
                select id from workspace_members where tenant=? and user_id=? and status='ACTIVE' limit 1
                """, context.tenant(), userId) != null) return;
        workspaces.verifyLimit(context, "MULTI_WORKSPACE", "maxSeats", """
                select count(distinct m.user_id) from workspace_members m
                join accounts_users a on a.tenant=m.tenant and a.user_id=m.user_id and a.status='ACTIVE'
                where m.tenant=? and m.status='ACTIVE'
                """);
    }
}
