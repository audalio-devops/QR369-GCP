package br.com.ia369.atendente.adapter.out.telnyx;

import br.com.ia369.atendente.domain.model.TranscriptLine;
import br.com.ia369.atendente.domain.port.ConversationGateway;
import com.fasterxml.jackson.core.type.TypeReference;
import com.telnyx.sdk.client.TelnyxClient;
import com.telnyx.sdk.core.JsonValue;
import com.telnyx.sdk.models.ai.conversations.Conversation;
import com.telnyx.sdk.models.ai.conversations.ConversationListParams;
import com.telnyx.sdk.models.ai.conversations.ConversationListResponse;
import com.telnyx.sdk.models.ai.conversations.ConversationRetrieveResponse;
import com.telnyx.sdk.models.ai.conversations.messages.MessageListPage;
import com.telnyx.sdk.models.ai.conversations.messages.MessageListResponse;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
public class TelnyxConversationAdapter implements ConversationGateway {

    private static final Logger log = LoggerFactory.getLogger(TelnyxConversationAdapter.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final TelnyxClient client;
    private final MeterRegistry meterRegistry;

    public TelnyxConversationAdapter(TelnyxClient client, MeterRegistry meterRegistry) {
        this.client = client;
        this.meterRegistry = meterRegistry;
    }

    @Override
    @Retry(name = "telnyxApi")
    @CircuitBreaker(name = "telnyxApi")
    public Optional<ConversationInfo> findConversationByCallControlId(String callControlId) {
        if (callControlId == null || callControlId.isBlank()) {
            return Optional.empty();
        }
        try {
            ConversationListResponse response = client.ai().conversations().list(
                    ConversationListParams.builder()
                            .metadataCallControlId(callControlId)
                            .limit(5L)
                            .build()
            );
            return response.data().stream().findFirst().map(this::toConversationInfo);
        } catch (RuntimeException e) {
            recordApiError("list_conversations_by_control_id", e);
            log.warn("Erro ao buscar conversa por call_control_id {}: {}", callControlId, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    @Retry(name = "telnyxApi")
    @CircuitBreaker(name = "telnyxApi")
    public Optional<ConversationInfo> findConversationByEndUserAndWindow(String endUserPhone, Instant from, Instant to) {
        if (endUserPhone == null || endUserPhone.isBlank()) {
            return Optional.empty();
        }
        try {
            ConversationListResponse response = client.ai().conversations().list(
                    ConversationListParams.builder()
                            .metadataTelnyxEndUserTarget(endUserPhone)
                            .order("desc")
                            .limit(10L)
                            .build()
            );
            return response.data().stream()
                    .filter(c -> {
                        Instant created = c.createdAt() != null ? c.createdAt().toInstant() : null;
                        if (created == null) return true;
                        boolean afterFrom = from == null || !created.isBefore(from.minusSeconds(30));
                        boolean beforeTo = to == null || !created.isAfter(to.plusSeconds(300));
                        return afterFrom && beforeTo;
                    })
                    .findFirst()
                    .map(this::toConversationInfo);
        } catch (RuntimeException e) {
            recordApiError("list_conversations_by_target", e);
            log.warn("Erro ao buscar conversa por destino {}: {}", endUserPhone, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    @Retry(name = "telnyxApi")
    @CircuitBreaker(name = "telnyxApi")
    public Optional<ConversationInfo> getConversation(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return Optional.empty();
        }
        try {
            ConversationRetrieveResponse response = client.ai().conversations().retrieve(conversationId);
            return response.data().map(this::toConversationInfo);
        } catch (RuntimeException e) {
            recordApiError("get_conversation", e);
            log.warn("Erro ao consultar conversa {}: {}", conversationId, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    @Retry(name = "telnyxApi")
    @CircuitBreaker(name = "telnyxApi")
    public List<TranscriptLine> listMessages(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return List.of();
        }
        try {
            MessageListPage page = client.ai().conversations().messages().list(conversationId);
            List<TranscriptLine> unordered = new ArrayList<>();
            for (MessageListResponse msg : page.autoPager()) {
                String role = msg.role() != null ? msg.role().asString() : "unknown";
                String text = msg.text() != null ? msg.text() : "";
                Instant spokenAt = msg.sentAt()
                        .or(msg::createdAt)
                        .map(OffsetDateTime::toInstant)
                        .orElse(null);

                Map<String, Object> raw = new LinkedHashMap<>();
                raw.put("role", role);
                if (msg.toolCalls().isPresent() && !msg.toolCalls().get().isEmpty()) {
                    raw.put("toolCalls", msg.toolCalls().get().stream()
                            .map(tc -> JsonValue.from(tc).convert(MAP_TYPE))
                            .toList());
                    if (text.isBlank()) {
                        text = "[tool_call]";
                    }
                }
                unordered.add(new TranscriptLine(0, role, text, spokenAt, raw));
            }
            // A API da Telnyx retorna as mensagens da mais recente para a mais antiga;
            // reordena por spokenAt (ascendente) antes de numerar o seq, para que a
            // transcrição fique na ordem real da conversa.
            unordered.sort(Comparator.comparing(
                    TranscriptLine::spokenAt, Comparator.nullsLast(Comparator.naturalOrder())));
            List<TranscriptLine> lines = new ArrayList<>();
            int seq = 1;
            for (TranscriptLine t : unordered) {
                lines.add(new TranscriptLine(seq++, t.role(), t.text(), t.spokenAt(), t.raw()));
            }
            return lines;
        } catch (RuntimeException e) {
            recordApiError("list_conversation_messages", e);
            log.warn("Erro ao listar mensagens da conversa {}: {}", conversationId, e.getMessage());
            return List.of();
        }
    }

    private ConversationInfo toConversationInfo(Conversation c) {
        Map<String, JsonValue> metadata = c.metadata() != null
                ? c.metadata()._additionalProperties()
                : Map.of();

        return new ConversationInfo(
                c.id(),
                extractString(metadata, "call_control_id"),
                extractString(metadata, "call_session_id"),
                extractString(metadata, "call_leg_id"),
                c.createdAt() != null ? c.createdAt().toInstant() : null
        );
    }

    private String extractString(Map<String, JsonValue> metadata, String key) {
        JsonValue val = metadata.get(key);
        if (val == null) {
            return null;
        }
        try {
            return val.convert(String.class);
        } catch (Exception e) {
            return null;
        }
    }

    private void recordApiError(String endpoint, Exception e) {
        meterRegistry.counter("telnyx_api_errors_total",
                "endpoint", endpoint,
                "code", e.getClass().getSimpleName()
        ).increment();
    }
}

