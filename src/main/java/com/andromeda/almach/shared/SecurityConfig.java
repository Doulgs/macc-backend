package com.andromeda.almach.shared;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;

import java.io.IOException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

@Configuration
public class SecurityConfig {
    public static final String ISSUER = "almach-api";
    public static final String AUDIENCE = "almach-app";

    private static byte[] pem(String value) {
        return Base64.getDecoder().decode(value.replace("\\n", "\n")
                .replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s+", ""));
    }

    private static void problem(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.getWriter().write("""
                {"type":"about:blank","title":"Acesso não autorizado","status":%d,"code":"%s"}
                """.formatted(status, code));
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    RSAKey jwtKey(@Value("${almach.jwt-private-key}") String privateKey,
                  @Value("${almach.jwt-public-key}") String publicKey,
                  @Value("${almach.dev-mode}") boolean devMode) throws Exception {
        if (devMode && privateKey.isBlank() && publicKey.isBlank()) {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            var pair = generator.generateKeyPair();
            return new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                    .privateKey((RSAPrivateKey) pair.getPrivate()).keyID("almach").build();
        }
        if (privateKey.isBlank() || publicKey.isBlank()) {
            throw new IllegalStateException("Configure JWT_PRIVATE_KEY and JWT_PUBLIC_KEY");
        }
        var factory = KeyFactory.getInstance("RSA");
        var pub = (RSAPublicKey) factory.generatePublic(new X509EncodedKeySpec(pem(publicKey)));
        var priv = (RSAPrivateKey) factory.generatePrivate(new PKCS8EncodedKeySpec(pem(privateKey)));
        return new RSAKey.Builder(pub).privateKey(priv).keyID("almach").build();
    }

    @Bean
    JwtEncoder jwtEncoder(RSAKey key) {
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)));
    }

    @Bean
    JwtDecoder jwtDecoder(RSAKey key) throws Exception {
        var decoder = NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey()).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(ISSUER), new JwtAudienceValidator(AUDIENCE)));
        return decoder;
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, @Value("${almach.dev-mode}") boolean devMode) throws Exception {
        http.csrf(csrf -> csrf.disable()).requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**",
                            "/api/v1/public/branding", "/api/v1/messaging/webhook").permitAll();
                    if (devMode) {
                        auth.requestMatchers("/v3/api-docs/**", "/v3/api-docs.yaml", "/swagger-ui/**",
                                "/swagger-ui.html", "/actuator/info", "/actuator/prometheus").permitAll();
                    }
                    auth.requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/auth/select-account",
                            "/api/v1/auth/google", "/api/v1/auth/google/register",
                            "/api/v1/auth/refresh", "/api/v1/auth/forgot-password", "/api/v1/auth/reset-password",
                            "/api/v1/auth/verify-email", "/api/v1/auth/resend-verification",
                            "/api/v1/invitations/accept", "/api/v1/billing/webhook", "/api/v1/messaging/webhook").permitAll();
                    auth.requestMatchers("/api/v1/**").authenticated().anyRequest().denyAll();
                })
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, error) -> problem(response, 401, "INVALID_CREDENTIALS"))
                        .accessDeniedHandler((request, response, error) -> problem(response, 403, "ACCESS_DENIED")))
                .oauth2ResourceServer(oauth -> oauth
                        .authenticationEntryPoint((request, response, error) -> problem(response, 401, "INVALID_CREDENTIALS"))
                        .jwt(jwt -> {
                        }));
        return http.build();
    }
}
