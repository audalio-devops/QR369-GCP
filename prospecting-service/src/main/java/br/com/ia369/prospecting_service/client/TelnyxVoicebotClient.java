package br.com.ia369.prospecting_service.client;

import br.com.ia369.prospecting_service.exception.VoicebotUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * Cliente HTTP do telnyx-voicebot (motor de ligações da Antonella).
 * Ativo apenas quando {@code prospecting.channel=VOICE}.
 *
 * Erros 4xx (número inválido, bloqueado etc.) são propagados como
 * {@link org.springframework.web.client.HttpClientErrorException}; falhas de conexão e 5xx
 * viram {@link VoicebotUnavailableException}.
 */
@Component
@ConditionalOnProperty(name = "prospecting.channel", havingValue = "VOICE")
public class TelnyxVoicebotClient {

    private static final Logger log = LoggerFactory.getLogger(TelnyxVoicebotClient.class);

    public record CallInfo(String id, String status, String telnyxStatus, String answeredBy, String lastError) {
    }

    private final RestClient restClient;

    public TelnyxVoicebotClient(
            @Value("${telnyx-voicebot.base-url:http://localhost:8087}") String baseUrl,
            @Value("${telnyx-voicebot.api-token:}") String apiToken) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout((int) Duration.ofSeconds(5).toMillis());
        factory.setReadTimeout((int) Duration.ofSeconds(20).toMillis());
        RestClient.Builder builder = RestClient.builder().baseUrl(baseUrl).requestFactory(factory);
        if (apiToken != null && !apiToken.isBlank()) {
            builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiToken.trim());
        } else {
            log.warn("telnyx-voicebot.api-token não configurado: as chamadas à API do voicebot serão rejeitadas (401).");
        }
        this.restClient = builder.build();
    }

    /** @return true se o voicebot responde 2xx em /actuator/health. */
    public boolean isAvailable() {
        try {
            restClient.get().uri("/actuator/health").retrieve().toBodilessEntity();
            return true;
        } catch (Exception ex) {
            log.warn("Telnyx Voicebot indisponível: {}", ex.getMessage());
            return false;
        }
    }

    /**
     * Dispara uma ligação.
     *
     * @param toE164      destino em E.164 (ex.: +551133334444)
     * @param externalRef referência do lead (aparece no pacote da chamada)
     * @param variables   variáveis dinâmicas do assistente (valores nulos são descartados)
     * @return id da chamada no voicebot
     */
    @SuppressWarnings("unchecked")
    public String startCall(String toE164, String externalRef, Map<String, String> variables) {
        Map<String, Object> body = new HashMap<>();
        body.put("to", toE164);
        body.put("externalRef", externalRef);
        Map<String, String> vars = new HashMap<>();
        if (variables != null) {
            variables.forEach((k, v) -> {
                if (v != null && !v.isBlank()) {
                    vars.put(k, v);
                }
            });
        }
        if (!vars.isEmpty()) {
            body.put("variables", vars);
        }
        try {
            Map<String, Object> resp = restClient.post()
                    .uri("/api/v1/calls")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(Map.class);
            Object id = resp != null ? resp.get("id") : null;
            if (id == null) {
                throw new IllegalStateException("Resposta do voicebot sem 'id' da chamada");
            }
            return id.toString();
        } catch (ResourceAccessException | HttpServerErrorException ex) {
            throw new VoicebotUnavailableException("Telnyx Voicebot indisponível: " + ex.getMessage(), ex);
        }
    }

    @SuppressWarnings("unchecked")
    public CallInfo getCall(String callId) {
        try {
            Map<String, Object> resp = restClient.get().uri("/api/v1/calls/{id}", callId).retrieve().body(Map.class);
            if (resp == null) {
                return new CallInfo(callId, null, null, null, null);
            }
            return new CallInfo(callId, str(resp.get("status")), str(resp.get("telnyxStatus")),
                    str(resp.get("answeredBy")), str(resp.get("lastError")));
        } catch (ResourceAccessException | HttpServerErrorException ex) {
            throw new VoicebotUnavailableException("Telnyx Voicebot indisponível: " + ex.getMessage(), ex);
        }
    }

    private static String str(Object o) {
        return o != null ? o.toString() : null;
    }
}
