package br.com.ia369.atendente.adapter.out.llm;

import br.com.ia369.atendente.config.AnthropicProperties;
import br.com.ia369.atendente.domain.model.TranscriptLine;
import br.com.ia369.atendente.domain.port.LeadClassifierGateway;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class AnthropicLeadClassifierAdapter implements LeadClassifierGateway {

    private static final Logger log = LoggerFactory.getLogger(AnthropicLeadClassifierAdapter.class);
    private static final Set<String> VALID_STATUSES = Set.of("HOT", "COLD");

    private static final String SYSTEM_PROMPT = """
            Você analisa a transcrição de uma ligação de prospecção comercial em português e classifica o lead.
            Responda APENAS com um objeto JSON, sem nenhum texto antes ou depois, no formato exato:
            {"leadStatus":"HOT"|"COLD","reason":"justificativa curta em português, 1-2 frases","bestContactWindow":"dia/horário mencionado para contato, em texto livre, ou null se não foi mencionado"}
            HOT = o lead demonstrou interesse real e/ou aceitou agendar um próximo contato.
            COLD = o lead recusou, não demonstrou interesse, ou a ligação não avançou.
            """;

    private final AnthropicProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public AnthropicLeadClassifierAdapter(AnthropicProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    @Retry(name = "leadClassifier")
    @CircuitBreaker(name = "leadClassifier")
    public Optional<Classification> classify(List<TranscriptLine> transcript) {
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            log.debug("ANTHROPIC_API_KEY não configurada — pulando classificação de lead");
            return Optional.empty();
        }
        if (transcript == null || transcript.isEmpty()) {
            return Optional.empty();
        }

        try {
            String conversation = transcript.stream()
                    .map(line -> line.role() + ": " + line.text())
                    .collect(Collectors.joining("\n"));

            String baseUrl = properties.baseUrl() != null && !properties.baseUrl().isBlank()
                    ? properties.baseUrl()
                    : "https://api.anthropic.com";
            String model = properties.model() != null && !properties.model().isBlank()
                    ? properties.model()
                    : "claude-haiku-5-5";
            int maxTokens = properties.maxTokens() > 0 ? properties.maxTokens() : 512;

            ObjectNode message = objectMapper.createObjectNode();
            message.put("role", "user");
            message.put("content", "Transcrição da ligação:\n" + conversation);

            ObjectNode body = objectMapper.createObjectNode();
            body.put("model", model);
            body.put("max_tokens", maxTokens);
            body.put("system", SYSTEM_PROMPT);
            body.putArray("messages").add(message);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/v1/messages"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .header("x-api-key", properties.apiKey())
                    .header("anthropic-version", "2023-06-01")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Classificação de lead falhou (HTTP {}): {}", response.statusCode(), truncate(response.body()));
                return Optional.empty();
            }

            JsonNode root = objectMapper.readTree(response.body());
            String text = null;
            for (JsonNode block : root.path("content")) {
                if ("text".equals(block.path("type").asText())) {
                    text = block.path("text").asText(null);
                    break;
                }
            }
            if (text == null || text.isBlank()) {
                log.warn("Resposta da Anthropic sem bloco de texto (pode ter vindo só 'thinking'): {}", truncate(response.body()));
                return Optional.empty();
            }

            return parseClassification(text);
        } catch (Exception e) {
            log.warn("Erro ao classificar lead via Anthropic: {}", e.getMessage());
            return Optional.empty();
        }
    }

    private Optional<Classification> parseClassification(String text) {
        try {
            JsonNode json = objectMapper.readTree(text.trim());
            String leadStatus = json.path("leadStatus").asText(null);
            if (leadStatus == null || !VALID_STATUSES.contains(leadStatus.toUpperCase())) {
                log.warn("leadStatus inválido/ausente na classificação: {}", truncate(text));
                return Optional.empty();
            }
            String reason = json.path("reason").asText(null);
            JsonNode windowNode = json.get("bestContactWindow");
            String bestContactWindow = (windowNode != null && !windowNode.isNull())
                    ? windowNode.asText(null)
                    : null;
            return Optional.of(new Classification(leadStatus.toUpperCase(), reason, bestContactWindow));
        } catch (Exception e) {
            log.warn("Resposta da Anthropic não é um JSON válido: {} ({})", truncate(text), e.getMessage());
            return Optional.empty();
        }
    }

    private static String truncate(String s) {
        if (s == null) return null;
        return s.length() > 500 ? s.substring(0, 500) : s;
    }
}
