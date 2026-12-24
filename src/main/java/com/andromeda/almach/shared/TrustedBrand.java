package com.andromeda.almach.shared;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class TrustedBrand {
    private final SqlStore store;
    private final Set<String> defaultHosts;
    private final byte[] secret;

    public TrustedBrand(SqlStore store, @Value("${almach.public-hosts}") String defaultHosts,
                        @Value("${almach.bff-secret}") String secret) {
        this.store = store;
        this.defaultHosts = Arrays.stream(defaultHosts.split(","))
                .map(String::strip).map(value -> value.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    public Map<String, Object> resolve(HttpServletRequest request) {
        String host = host(request);
        var result = store.row("select * from almach_brand(?,?)", host, defaultHosts.contains(host));
        if (result == null) throw ApiError.missing();
        return result;
    }

    public String frontendOrigin(HttpServletRequest request, String defaultOrigin) {
        if ("almach".equals(resolve(request).get("slug"))) return defaultOrigin;
        return "https://" + host(request);
    }

    /** Address of the browser. The BFF forwards it with the shared secret; any other caller is its own client. */
    public String clientAddress(HttpServletRequest request) {
        String forwarded = trustedProxy(request) ? request.getHeader("X-Almach-Client-IP") : null;
        return forwarded != null && forwarded.matches("[0-9A-Fa-f:.]{2,45}") ? forwarded : request.getRemoteAddr();
    }

    /** Headers that keep the brand and the address of the person when the application calls its own API for them. */
    public Map<String, String> forward(HttpServletRequest request) {
        if (secret.length == 0) return Map.of();
        return Map.of("X-Almach-BFF-Secret", new String(secret, StandardCharsets.UTF_8), "X-Forwarded-Host", host(request),
                "X-Almach-Client-IP", clientAddress(request));
    }

    private boolean trustedProxy(HttpServletRequest request) {
        String supplied = request.getHeader("X-Almach-BFF-Secret");
        return secret.length > 0 && supplied != null
                && MessageDigest.isEqual(secret, supplied.getBytes(StandardCharsets.UTF_8));
    }

    private String host(HttpServletRequest request) {
        return normalize(trustedProxy(request) ? request.getHeader("X-Forwarded-Host") : request.getServerName());
    }

    private String normalize(String host) {
        if (host == null || !host.matches("[A-Za-z0-9.-]{1,253}(:[0-9]{1,5})?")) {
            throw ApiError.bad("Domínio inválido.");
        }
        String canonical = URI.create("http://" + host).getHost();
        if (canonical == null) throw ApiError.bad("Domínio inválido.");
        return canonical.toLowerCase(Locale.ROOT);
    }
}
