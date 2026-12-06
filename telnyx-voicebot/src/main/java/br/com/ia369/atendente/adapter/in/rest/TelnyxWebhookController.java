package br.com.ia369.atendente.adapter.in.rest;

import br.com.ia369.atendente.adapter.in.webhook.RawBodyCachingFilter;
import br.com.ia369.atendente.application.HandleCallStatusUseCase;
import br.com.ia369.atendente.application.HandleConversationEventUseCase;
import br.com.ia369.atendente.application.HandleRecordingUseCase;
import br.com.ia369.atendente.config.TelnyxProperties;
import br.com.ia369.atendente.domain.port.WebhookEventRepository;
import com.telnyx.sdk.client.TelnyxClient;
import com.telnyx.sdk.core.UnwrapWebhookParams;
import com.telnyx.sdk.core.http.Headers;
import com.telnyx.sdk.models.webhooks.CallAnsweredWebhookEvent;
import com.telnyx.sdk.models.webhooks.CallConversationCreatedWebhookEvent;
import com.telnyx.sdk.models.webhooks.CallConversationEndedWebhookEvent;
import com.telnyx.sdk.models.webhooks.CallHangupWebhookEvent;
import com.telnyx.sdk.models.webhooks.CallRecordingSavedWebhookEvent;
import com.telnyx.sdk.models.webhooks.UnsafeUnwrapWebhookEvent;
import com.telnyx.sdk.models.webhooks.UnwrapWebhookEvent;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Optional;

@RestController
@RequestMapping("/webhooks/telnyx")
public class TelnyxWebhookController {

    private static final Logger log = LoggerFactory.getLogger(TelnyxWebhookController.class);

    private final TelnyxClient client;
    private final TelnyxProperties telnyxProperties;
    private final WebhookEventRepository webhookEventRepository;
    private final HandleCallStatusUseCase handleCallStatusUseCase;
    private final HandleRecordingUseCase handleRecordingUseCase;
    private final HandleConversationEventUseCase handleConversationEventUseCase;

    public TelnyxWebhookController(
            TelnyxClient client,
            TelnyxProperties telnyxProperties,
            WebhookEventRepository webhookEventRepository,
            HandleCallStatusUseCase handleCallStatusUseCase,
            HandleRecordingUseCase handleRecordingUseCase,
            HandleConversationEventUseCase handleConversationEventUseCase
    ) {
        this.client = client;
        this.telnyxProperties = telnyxProperties;
        this.webhookEventRepository = webhookEventRepository;
        this.handleCallStatusUseCase = handleCallStatusUseCase;
        this.handleRecordingUseCase = handleRecordingUseCase;
        this.handleConversationEventUseCase = handleConversationEventUseCase;
    }

    @PostMapping("/events")
    public ResponseEntity<Void> onEvent(
            HttpServletRequest request,
            @RequestHeader(value = "telnyx-signature-ed25519", required = false) String signature,
            @RequestHeader(value = "telnyx-timestamp", required = false) String timestamp
    ) {
        byte[] rawBody = extractRawBody(request);
        String body = new String(rawBody, StandardCharsets.UTF_8);

        Optional<CallAnsweredWebhookEvent> answered;
        Optional<CallHangupWebhookEvent> hangup;
        Optional<CallRecordingSavedWebhookEvent> recordingSaved;
        Optional<CallConversationCreatedWebhookEvent> conversationCreated;
        Optional<CallConversationEndedWebhookEvent> conversationEnded;
        try {
            if (telnyxProperties.verifyWebhookSignature()) {
                Headers headers = Headers.builder()
                        .put("telnyx-signature-ed25519", signature != null ? signature : "")
                        .put("telnyx-timestamp", timestamp != null ? timestamp : "")
                        .build();
                UnwrapWebhookEvent event = client.webhooks().unwrap(
                        UnwrapWebhookParams.builder().body(body).headers(headers).build());
                answered = event.callAnswered();
                hangup = event.callHangup();
                recordingSaved = event.callRecordingSaved();
                conversationCreated = event.callConversationCreated();
                conversationEnded = event.callConversationEnded();
            } else {
                UnsafeUnwrapWebhookEvent event = client.webhooks().unsafeUnwrap(body);
                answered = event.callAnswered();
                hangup = event.callHangup();
                recordingSaved = event.callRecordingSaved();
                conversationCreated = event.callConversationCreated();
                conversationEnded = event.callConversationEnded();
            }
        } catch (Exception e) {
            log.warn("Falha na verificação do webhook Telnyx: {}", e.getMessage());
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String eventKey = "telnyx-event:" + sha256Short(rawBody);
        if (!webhookEventRepository.registerIfNew("telnyx-events", eventKey, body)) {
            log.debug("Webhook Telnyx duplicado ignorado: {}", eventKey);
            return ResponseEntity.ok().build();
        }

        dispatchAnswered(answered);
        dispatchHangup(hangup);
        dispatchRecordingSaved(recordingSaved);
        dispatchConversationCreated(conversationCreated);
        dispatchConversationEnded(conversationEnded);

        webhookEventRepository.markProcessed(eventKey);
        return ResponseEntity.ok().build();
    }

    private void dispatchAnswered(Optional<CallAnsweredWebhookEvent> answered) {
        answered.flatMap(CallAnsweredWebhookEvent::data).flatMap(a -> a.payload())
                .ifPresent(payload -> handleCallStatusUseCase.handleAnsweredAsync(
                        new HandleCallStatusUseCase.CallAnsweredCommand(
                                payload.callControlId().orElse(null),
                                payload.startTime().map(OffsetDateTime::toInstant).orElse(null))));
    }

    private void dispatchHangup(Optional<CallHangupWebhookEvent> hangup) {
        hangup.flatMap(CallHangupWebhookEvent::data).ifPresent(data ->
                data.payload().ifPresent(payload ->
                        handleCallStatusUseCase.handleHangupAsync(new HandleCallStatusUseCase.CallHangupCommand(
                                payload.callControlId().orElse(null),
                                payload.hangupCause().map(cause -> cause.asString()).orElse(null),
                                payload.startTime().map(OffsetDateTime::toInstant).orElse(null),
                                data.occurredAt().map(OffsetDateTime::toInstant).orElse(null)))));
    }

    private void dispatchRecordingSaved(Optional<CallRecordingSavedWebhookEvent> recordingSaved) {
        recordingSaved.flatMap(CallRecordingSavedWebhookEvent::data).ifPresent(data ->
                data.payload().ifPresent(payload -> handleRecordingUseCase.handleAsync(
                        new HandleRecordingUseCase.RecordingSavedCommand(
                                payload.callSessionId().orElse(null),
                                payload.recordingUrls().flatMap(urls -> urls.mp3()).orElse(null),
                                payload.recordingStartedAt().map(OffsetDateTime::toInstant).orElse(null),
                                payload.recordingEndedAt().map(OffsetDateTime::toInstant).orElse(null),
                                payload.channels().map(c -> c.asString()).orElse(null)))));
    }

    private void dispatchConversationCreated(Optional<CallConversationCreatedWebhookEvent> conversationCreated) {
        conversationCreated.flatMap(CallConversationCreatedWebhookEvent::data).ifPresent(data ->
                data.payload().ifPresent(payload -> handleConversationEventUseCase.handleAsync(
                        new HandleConversationEventUseCase.ConversationEventCommand(
                                "call.conversation.created",
                                payload.conversationId().orElse(null),
                                payload.callControlId().orElse(null),
                                payload.callSessionId().orElse(null)))));
    }

    private void dispatchConversationEnded(Optional<CallConversationEndedWebhookEvent> conversationEnded) {
        conversationEnded.flatMap(CallConversationEndedWebhookEvent::data).ifPresent(data ->
                data.payload().ifPresent(payload -> handleConversationEventUseCase.handleAsync(
                        new HandleConversationEventUseCase.ConversationEventCommand(
                                "call.conversation.ended",
                                payload.conversationId().orElse(null),
                                payload.callControlId().orElse(null),
                                payload.callSessionId().orElse(null)))));
    }

    private static byte[] extractRawBody(HttpServletRequest request) {
        Object attr = request.getAttribute(RawBodyCachingFilter.RAW_BODY_ATTRIBUTE);
        if (attr instanceof byte[] cached) {
            return cached;
        }
        try {
            return request.getInputStream().readAllBytes();
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private static String sha256Short(byte[] bytes) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(hash).substring(0, 16);
        } catch (Exception e) {
            return String.valueOf(bytes.length);
        }
    }
}
