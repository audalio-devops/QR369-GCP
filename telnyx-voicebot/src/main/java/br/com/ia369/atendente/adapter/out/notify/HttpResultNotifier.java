package br.com.ia369.atendente.adapter.out.notify;

import br.com.ia369.atendente.adapter.in.rest.dto.CallPackageResponse;
import br.com.ia369.atendente.adapter.out.persistence.entity.OutboundNotificationEntity;
import br.com.ia369.atendente.adapter.out.persistence.repository.SpringDataOutboundNotificationRepository;
import br.com.ia369.atendente.config.AtendenteProperties;
import br.com.ia369.atendente.domain.model.CallRecord;
import br.com.ia369.atendente.domain.model.OutboundNotification;
import br.com.ia369.atendente.domain.port.ResultNotifier;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Component
public class HttpResultNotifier implements ResultNotifier {

    private static final Logger log = LoggerFactory.getLogger(HttpResultNotifier.class);
    public static final String SIGNATURE_HEADER = "X-Atendente-Signature";

    private final SpringDataOutboundNotificationRepository notificationRepository;
    private final AtendenteProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public HttpResultNotifier(
            SpringDataOutboundNotificationRepository notificationRepository,
            AtendenteProperties properties,
            ObjectMapper objectMapper
    ) {
        this.notificationRepository = notificationRepository;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    @Transactional
    public void enqueueNotification(CallRecord callRecord) {
        if (callRecord.callbackUrl() == null || callRecord.callbackUrl().isBlank()) {
            return;
        }
        Instant now = Instant.now();
        OutboundNotificationEntity entity = new OutboundNotificationEntity();
        entity.setId(UUID.randomUUID());
        entity.setCallId(callRecord.id());
        entity.setTargetUrl(callRecord.callbackUrl());
        entity.setStatus("PENDING");
        entity.setAttempts(0);
        entity.setNextAttemptAt(now);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        notificationRepository.save(entity);

        deliverNotification(toDomain(entity), callRecord);
    }

    @Override
    @Transactional
    public void deliverNotification(OutboundNotification notification, CallRecord callRecord) {
        OutboundNotificationEntity entity = notificationRepository.findById(notification.id()).orElse(null);
        if (entity == null) {
            return;
        }
        Instant now = Instant.now();
        int attempt = entity.getAttempts() + 1;
        entity.setAttempts(attempt);
        entity.setUpdatedAt(now);

        try {
            CallPackageResponse payload = CallPackageResponse.fromDomain(callRecord, "");
            String json = objectMapper.writeValueAsString(payload);

            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(URI.create(notification.targetUrl()))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));

            String secret = properties.notifyHmacSecret();
            if (secret != null && !secret.isBlank()) {
                reqBuilder.header(SIGNATURE_HEADER, "sha256=" + hmacSha256Hex(secret, json));
            }

            HttpResponse<String> response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                entity.setStatus("DELIVERED");
                entity.setLastError(null);
                log.info("Notificação entregue com sucesso para {} (HTTP {})", notification.targetUrl(), response.statusCode());
            } else {
                scheduleRetry(entity, now, attempt, "HTTP " + response.statusCode() + ": " + truncate(response.body()));
            }
        } catch (Exception e) {
            scheduleRetry(entity, now, attempt, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        notificationRepository.save(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public List<OutboundNotification> findDueNotifications(Instant now, int maxAttempts) {
        return notificationRepository.findDueNotifications(now, maxAttempts).stream()
                .map(this::toDomain)
                .toList();
    }

    private void scheduleRetry(OutboundNotificationEntity entity, Instant now, int attempt, String error) {
        long backoffSec = Math.min(3600L, 15L * (1L << Math.min(attempt - 1, 8)));
        entity.setStatus(attempt >= 8 ? "FAILED" : "PENDING");
        entity.setNextAttemptAt(now.plusSeconds(backoffSec));
        entity.setLastError(truncate(error));
        log.warn("Falha ao entregar notificação {} (tentativa {}): {}", entity.getId(), attempt, error);
    }

    public static String hmacSha256Hex(String secret, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("Erro ao calcular HMAC-SHA256", e);
        }
    }

    private OutboundNotification toDomain(OutboundNotificationEntity e) {
        return new OutboundNotification(
                e.getId(), e.getCallId(), e.getTargetUrl(), e.getStatus(),
                e.getAttempts(), e.getNextAttemptAt(), e.getLastError()
        );
    }

    private static String truncate(String s) {
        if (s == null) return null;
        return s.length() > 500 ? s.substring(0, 500) : s;
    }
}

