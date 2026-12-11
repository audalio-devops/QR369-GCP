package br.com.ia369.atendente.adapter.out.storage;

import br.com.ia369.atendente.config.AtendenteProperties;
import br.com.ia369.atendente.domain.port.RecordingStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.InputStream;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "atendente.storage.type", havingValue = "s3")
public class S3Storage implements RecordingStorage {

    private static final Logger log = LoggerFactory.getLogger(S3Storage.class);

    private final S3Client s3Client;
    private final String bucket;

    public S3Storage(AtendenteProperties properties) {
        AtendenteProperties.S3Config s3 = properties.storage().s3();
        this.bucket = s3.bucket();

        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(s3.region() != null && !s3.region().isBlank() ? s3.region() : "us-east-1"));

        if (s3.endpoint() != null && !s3.endpoint().isBlank()) {
            builder.endpointOverride(URI.create(s3.endpoint()))
                    .forcePathStyle(true);
        }
        if (s3.accessKey() != null && !s3.accessKey().isBlank()
                && s3.secretKey() != null && !s3.secretKey().isBlank()) {
            builder.credentialsProvider(StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(s3.accessKey(), s3.secretKey())
            ));
        } else {
            builder.credentialsProvider(DefaultCredentialsProvider.create());
        }

        this.s3Client = builder.build();
    }

    @Override
    public String store(UUID callId, String toNumber, Instant startedAt, byte[] audioBytes, String contentType) {
        String key = "calls/" + CallFileNaming.folderFor(toNumber) + "/" + CallFileNaming.timestampFor(startedAt) + "_audio.mp3";
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(contentType != null ? contentType : "audio/mpeg")
                .build();
        s3Client.putObject(request, RequestBody.fromBytes(audioBytes));
        log.info("Gravação enviada para S3/MinIO em s3://{}/{}", bucket, key);
        return key;
    }

    @Override
    public InputStream openStream(String storageKey) {
        GetObjectRequest request = GetObjectRequest.builder()
                .bucket(bucket)
                .key(storageKey)
                .build();
        return s3Client.getObject(request);
    }

    @Override
    public void delete(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            return;
        }
        DeleteObjectRequest request = DeleteObjectRequest.builder()
                .bucket(bucket)
                .key(storageKey)
                .build();
        s3Client.deleteObject(request);
    }

    @Override
    public boolean isHealthy() {
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
            return true;
        } catch (Exception e) {
            log.warn("Falha no healthcheck S3 para bucket {}: {}", bucket, e.getMessage());
            return false;
        }
    }
}

