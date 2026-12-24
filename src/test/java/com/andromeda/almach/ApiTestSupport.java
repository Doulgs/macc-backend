package com.andromeda.almach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the real API over HTTP against PostgreSQL, with the runtime role that is subject to RLS. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "almach.dev-mode=true", "almach.require-email-verification=false", "almach.mail-from=",
        "almach.bff-secret=" + ApiTestSupport.BFF_SECRET, "almach.public-hosts=localhost",
        "ALMACH_PURGE_INITIAL_DELAY_MS=3600000",
        "ALMACH_TRIAL_INITIAL_DELAY_MS=3600000"})
public abstract class ApiTestSupport {
    protected static final String BFF_SECRET = "integration-test-bff-secret";
    protected static final String PASSWORD = "integration-password";
    protected static final String TERMS = "2026-12-23";
    protected static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Sao_Paulo"));
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine")
            .withDatabaseName("almach").withUsername("postgres").withPassword("migrator")
            .withEnv("DB_PASSWORD", "runtime")
            .withCopyFileToContainer(MountableFile.forHostPath("docker/init-runtime.sh", 0755),
                    "/docker-entrypoint-initdb.d/20-runtime.sh");
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    static {
        POSTGRES.start();
    }

    @Autowired
    private Environment environment;
    @Autowired
    private ObjectMapper json;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "hourtech-app");
        registry.add("spring.datasource.password", () -> "runtime");
        registry.add("spring.flyway.url", POSTGRES::getJdbcUrl);
        registry.add("spring.flyway.user", () -> "postgres");
        registry.add("spring.flyway.password", () -> "migrator");
    }

    /** Connection that bypasses RLS, only to arrange or inspect state. */
    protected static Connection superuser() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), "postgres", "migrator");
    }

    protected static Connection runtime() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), "hourtech-app", "runtime");
    }

    protected Response call(String method, String path, Object body, Map<String, String> headers) {
        try {
            var request = HttpRequest.newBuilder(URI.create("http://localhost:"
                    + environment.getProperty("local.server.port") + "/api/v1" + path));
            headers.forEach(request::header);
            if (body != null) request.header("Content-Type", "application/json");
            request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(),
                    response.body().isBlank() ? json.createObjectNode() : json.readTree(response.body()));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** Each caller uses its own address, so the tests do not share rate limits. */
    protected static Map<String, String> fromAddress(String address) {
        return Map.of("X-Almach-BFF-Secret", BFF_SECRET, "X-Forwarded-Host", "localhost", "X-Almach-Client-IP", address);
    }

    protected static String randomAddress() {
        var bits = UUID.randomUUID().toString();
        return "fd00::" + bits.substring(0, 4) + ":" + bits.substring(4, 8) + ":" + bits.substring(9, 13);
    }

    protected Actor register() {
        String email = UUID.randomUUID() + "@example.test";
        var session = call("POST", "/auth/register", Map.of("fullName", "Test Owner", "email", email,
                "password", PASSWORD, "termsVersion", TERMS, "workspace", Map.of("legalName", "Company " + email)), fromAddress(randomAddress()));
        assertThat(session.status()).as(session.body().toString()).isEqualTo(201);
        return actor(session.body(), email);
    }

    protected Actor actor(JsonNode session, String email) {
        String token = session.get("accessToken").asString();
        var me = call("GET", "/auth/me", null, Map.of("Authorization", "Bearer " + token));
        assertThat(me.status()).as(me.body().toString()).isEqualTo(200);
        return new Actor(token, session.get("refreshToken").asString(), session.get("accountSlug").asString(),
                me.body().get("activeWorkspaceId").asString(), me.body().get("account").get("id").asString(), email);
    }

    protected record Response(int status, JsonNode body) {
        public String text(String field) {
            return body.get(field).asString();
        }

        public Response expect(int expected) {
            assertThat(status).as(String.valueOf(body)).isEqualTo(expected);
            return this;
        }
    }

    protected final class Actor {
        public final String token;
        public final String refreshToken;
        public final String slug;
        public final String workspace;
        public final String account;
        public final String email;

        private Actor(String token, String refreshToken, String slug, String workspace, String account, String email) {
            this.token = token;
            this.refreshToken = refreshToken;
            this.slug = slug;
            this.workspace = workspace;
            this.account = account;
            this.email = email;
        }

        public Response get(String path) {
            return send("GET", path, null, null, workspace);
        }

        public Response post(String path, Object body) {
            return send("POST", path, body, null, workspace);
        }

        public Response post(String path, Object body, String key) {
            return send("POST", path, body, key, workspace);
        }

        public Response patch(String path, Object body) {
            return send("PATCH", path, body, null, workspace);
        }

        public Response send(String method, String path, Object body, String key, String workspaceId) {
            var headers = new HashMap<String, String>();
            headers.put("Authorization", "Bearer " + token);
            headers.put("X-Workspace-Id", workspaceId);
            if (key != null) headers.put("Idempotency-Key", key);
            return call(method, path, body, headers);
        }

        public String financialAccount(String balance) {
            return post("/financial-accounts", Map.of("name", "Bank", "type", "BANK", "initialBalance", balance,
                    "openingDate", TODAY.toString())).expect(201).text("id");
        }

        public String financialAccount(String type, String balance) {
            return post("/financial-accounts", Map.of("name", type, "type", type, "initialBalance", balance,
                    "openingDate", TODAY.toString())).expect(201).text("id");
        }

        public String balance(String accountId) {
            return get("/financial-accounts/" + accountId).expect(200).text("balance");
        }

        public Map<String, Object> sale(String total, int installments) {
            String customer = get("/customers/default-consumer").expect(200).text("id");
            return Map.of("customerId", customer, "installmentCount", installments, "firstDueDate", TODAY.toString(),
                    "items", List.of(Map.of("description", "Service", "quantity", "1", "unitPrice", total)));
        }
    }
}
