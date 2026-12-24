package com.andromeda.almach;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class IdentityIntegrationTest extends ApiTestSupport {
    private Response login(String address, String email, String password) {
        return call("POST", "/auth/login", Map.of("email", email, "password", password), fromAddress(address));
    }

    @Test
    void shouldLimitTheAbusiveClientWithoutBlockingOthers() {
        var owner = register();
        String attacker = randomAddress();
        for (int attempt = 0; attempt < 8; attempt++) login(attacker, owner.email, "wrong-password").expect(401);

        login(attacker, owner.email, PASSWORD).expect(429);
        login(randomAddress(), owner.email, PASSWORD).expect(200);
    }

    @Test
    void shouldIgnoreAClientAddressSentWithoutTheBffSecret() {
        String email = UUID.randomUUID() + "@example.test";
        Response last = null;
        for (int attempt = 0; attempt < 9; attempt++) {
            last = call("POST", "/auth/login", Map.of("email", email, "password", "wrong-password"),
                    Map.of("X-Almach-Client-IP", randomAddress()));
        }
        last.expect(429);
    }

    @Test
    void shouldRevokeTheSessionFamilyWhenARefreshTokenIsReused() {
        var owner = register();
        Map<String, Object> refresh = Map.of("accountSlug", owner.slug, "refreshToken", owner.refreshToken);
        var renewed = call("POST", "/auth/refresh", refresh, fromAddress(randomAddress())).expect(200);

        call("POST", "/auth/refresh", refresh, fromAddress(randomAddress())).expect(401);

        call("GET", "/auth/me", null, Map.of("Authorization", "Bearer " + renewed.text("accessToken"))).expect(401);
    }

    @Test
    void shouldReleaseTheSeatOfARevokedMemberAndCheckItOnReturn() throws Exception {
        var owner = register();
        limitSeats(owner.account, 2);
        accept(owner, "first").expect(200);
        accept(owner, "second").expect(409);
        String member = member(owner);

        owner.patch("/memberships/" + member, Map.of("status", "REVOKED")).expect(200);
        accept(owner, "third").expect(200);

        owner.patch("/memberships/" + member, Map.of("status", "ACTIVE")).expect(409);
    }

    private String member(Actor owner) {
        for (var row : owner.get("/memberships").expect(200).body().get("items")) {
            if (row.get("role").asString().equals("SALES")) return row.get("id").asString();
        }
        throw new AssertionError("Member not found");
    }

    private Response accept(Actor owner, String name) {
        var invitation = owner.post("/invitations", Map.of("email", name + "-" + UUID.randomUUID() + "@example.test",
                "workspaceId", owner.workspace, "role", "SALES")).expect(201);
        String url = invitation.text("inviteUrl");
        String token = url.substring(url.lastIndexOf('/') + 1, url.indexOf('?'));
        return call("POST", "/invitations/accept", Map.of("accountSlug", owner.slug, "token", token,
                "fullName", name, "password", PASSWORD), fromAddress(randomAddress()));
    }

    private void limitSeats(String account, int seats) throws Exception {
        try (var connection = superuser(); var statement = connection.prepareStatement("""
                update account_features set limits_json=jsonb_build_object('maxSeats',?::int)
                where account_id=?::uuid and feature_id=(select id from features where feature_key='MULTI_WORKSPACE')
                """)) {
            statement.setInt(1, seats);
            statement.setString(2, account);
            assertThat(statement.executeUpdate()).isEqualTo(1);
        }
    }

    @Test
    void shouldPurgeOnlyExpiredRecords() throws Exception {
        var owner = register();
        owner.post("/sales", owner.sale("10.00", 1), "expired").expect(201);
        owner.post("/sales", owner.sale("20.00", 1), "current").expect(201);
        try (var admin = superuser(); var runtime = runtime()) {
            admin.createStatement().executeUpdate("""
                    update idempotency_keys set expires_at=now()-interval '1 minute' where key='expired'
                    """);
            runtime.createStatement().executeQuery("select almach_purge_expired(100)");
            var keys = admin.createStatement().executeQuery("""
                    select count(*) filter (where key='expired'), count(*) filter (where key='current') from idempotency_keys
                    """);
            keys.next();
            assertThat(keys.getInt(1)).isZero();
            assertThat(keys.getInt(2)).isEqualTo(1);
        }
        owner.get("/sales").expect(200);
    }
}
