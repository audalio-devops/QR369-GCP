package br.com.ia369.atendente.adapter.out.zapi;

import br.com.ia369.atendente.config.ZApiProperties;
import br.com.ia369.atendente.domain.model.CallRecord;
import br.com.ia369.atendente.domain.port.LeadAlertNotifier;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

@Component
public class ZApiLeadAlertAdapter implements LeadAlertNotifier {

    private static final Logger log = LoggerFactory.getLogger(ZApiLeadAlertAdapter.class);

    private final ZApiProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public ZApiLeadAlertAdapter(ZApiProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public void notifyHotLead(CallRecord call) {
        if (isBlank(properties.instance()) || isBlank(properties.token())
                || isBlank(properties.clientToken()) || isBlank(properties.alertPhoneNumber())) {
            log.debug("Z-API não configurada — pulando alerta de lead quente");
            return;
        }
        try {
            String baseUrl = !isBlank(properties.baseUrl()) ? properties.baseUrl() : "https://api.z-api.io";
            String url = baseUrl + "/instances/" + properties.instance() + "/token/" + properties.token() + "/send-text";

            ObjectNode body = objectMapper.createObjectNode();
            body.put("phone", normalizePhone(properties.alertPhoneNumber()));
            body.put("message", buildMessage(call));

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .header("Client-Token", properties.clientToken())
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("Falha ao enviar alerta WhatsApp de lead quente (HTTP {}): {}",
                        response.statusCode(), truncate(response.body()));
            } else {
                log.info("Alerta de lead quente enviado via WhatsApp (callId={})", call.id());
            }
        } catch (Exception e) {
            log.warn("Erro ao enviar alerta WhatsApp de lead quente (callId={}): {}", call.id(), e.getMessage());
        }
    }

    private String buildMessage(CallRecord call) {
        StringBuilder sb = new StringBuilder();
        sb.append("🔥 Lead QUENTE identificado!\n");
        sb.append("Telefone: ").append(call.toNumber()).append('\n');
        if (!isBlank(call.leadClassificationReason())) {
            sb.append("Motivo: ").append(call.leadClassificationReason()).append('\n');
        }
        if (!isBlank(call.bestContactWindow())) {
            sb.append("Melhor contato: ").append(call.bestContactWindow()).append('\n');
        }
        if (!isBlank(call.externalRef())) {
            sb.append("Ref: ").append(call.externalRef());
        }
        return sb.toString().strip();
    }

    private static String normalizePhone(String raw) {
        String digits = raw.replaceAll("\\D", "");
        return digits.startsWith("55") ? digits : "55" + digits;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String truncate(String s) {
        if (s == null) return null;
        return s.length() > 300 ? s.substring(0, 300) : s;
    }
}
