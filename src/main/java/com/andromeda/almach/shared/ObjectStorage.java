package com.andromeda.almach.shared;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;
import java.time.Duration;

/**
 * Private S3-compatible bucket (Backblaze B2). Objects are never public: reads go through short-lived signed URLs.
 * Disabled when any setting is blank; callers then get 503.
 */
@Component
public class ObjectStorage {
    private static final Logger log = LoggerFactory.getLogger(ObjectStorage.class);

    private final String bucket;
    private final S3Client client;
    private final S3Presigner presigner;

    public ObjectStorage(@Value("${almach.storage.endpoint:}") String endpoint,
                         @Value("${almach.storage.region:}") String region,
                         @Value("${almach.storage.bucket:}") String bucket,
                         @Value("${almach.storage.access-key-id:}") String accessKeyId,
                         @Value("${almach.storage.secret-access-key:}") String secretAccessKey) {
        this.bucket = bucket;
        if (endpoint.isBlank() || region.isBlank() || bucket.isBlank() || accessKeyId.isBlank() || secretAccessKey.isBlank()) {
            client = null;
            presigner = null;
            return;
        }
        var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKeyId, secretAccessKey));
        var configuration = S3Configuration.builder().pathStyleAccessEnabled(true).build();
        client = S3Client.builder()
                .endpointOverride(URI.create(endpoint))
                .region(Region.of(region))
                .credentialsProvider(credentials)
                .serviceConfiguration(configuration)
                .httpClientBuilder(UrlConnectionHttpClient.builder()
                        .connectionTimeout(Duration.ofSeconds(5))
                        .socketTimeout(Duration.ofSeconds(20)))
                .build();
        presigner = S3Presigner.builder()
                .endpointOverride(URI.create(endpoint))
                .region(Region.of(region))
                .credentialsProvider(credentials)
                .serviceConfiguration(configuration)
                .build();
    }

    public boolean enabled() {
        return client != null;
    }

    public void put(String key, byte[] content, String contentType) {
        try {
            require().putObject(request -> request.bucket(bucket).key(key).contentType(contentType)
                    .cacheControl("private, max-age=86400"), RequestBody.fromBytes(content));
        } catch (RuntimeException error) {
            log.warn("Object storage upload failed for {}", key, error);
            throw unavailable();
        }
    }

    public byte[] get(String key) {
        try {
            return require().getObjectAsBytes(request -> request.bucket(bucket).key(key)).asByteArray();
        } catch (ApiError disabled) {
            throw disabled;
        } catch (RuntimeException error) {
            log.warn("Object storage download failed for {}", key, error);
            throw new ApiError(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE", "Arquivo indisponível no momento.");
        }
    }

    /** Best effort: a failure leaves an orphan object, never an error for the caller. */
    public void delete(String key) {
        if (key == null || !enabled()) return;
        try {
            client.deleteObject(request -> request.bucket(bucket).key(key));
        } catch (RuntimeException error) {
            log.warn("Object storage delete failed for {}", key, error);
        }
    }

    public String signedUrl(String key, Duration validity) {
        require();
        return presigner.presignGetObject(request -> request.signatureDuration(validity)
                .getObjectRequest(get -> get.bucket(bucket).key(key))).url().toString();
    }

    private S3Client require() {
        if (client == null) throw unavailable();
        return client;
    }

    private static ApiError unavailable() {
        return new ApiError(HttpStatus.SERVICE_UNAVAILABLE, "STORAGE_UNAVAILABLE",
                "Armazenamento de imagens indisponível no momento.");
    }

    @PreDestroy
    void close() {
        if (client != null) client.close();
        if (presigner != null) presigner.close();
    }
}
