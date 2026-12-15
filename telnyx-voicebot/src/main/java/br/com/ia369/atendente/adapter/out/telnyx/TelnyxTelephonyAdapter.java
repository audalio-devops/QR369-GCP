package br.com.ia369.atendente.adapter.out.telnyx;

import br.com.ia369.atendente.config.TelnyxProperties;
import br.com.ia369.atendente.domain.port.TelephonyGateway;
import com.telnyx.sdk.client.TelnyxClient;
import com.telnyx.sdk.core.JsonValue;
import com.telnyx.sdk.models.calls.CallAssistantRequest;
import com.telnyx.sdk.models.calls.CallDialParams;
import com.telnyx.sdk.models.calls.CallDialResponse;
import com.telnyx.sdk.models.recordings.RecordingListParams;
import com.telnyx.sdk.models.recordings.RecordingResponseData;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

@Component
public class TelnyxTelephonyAdapter implements TelephonyGateway {

    private static final Logger log = LoggerFactory.getLogger(TelnyxTelephonyAdapter.class);

    private final TelnyxClient client;
    private final TelnyxProperties properties;
    private final MeterRegistry meterRegistry;
    private final HttpClient httpClient;

    public TelnyxTelephonyAdapter(
            TelnyxClient client,
            TelnyxProperties properties,
            MeterRegistry meterRegistry) {
        this.client = client;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    @CircuitBreaker(name = "telnyxApi")
    public StartedCall startAiCall(
            String from,
            String to,
            String assistantId,
            Map<String, String> dynamicVariables,
            String webhookUrl) {
        CallAssistantRequest.Builder assistantBuilder = CallAssistantRequest.builder().id(assistantId);
        if (dynamicVariables != null && !dynamicVariables.isEmpty()) {
            CallAssistantRequest.DynamicVariables.Builder varsBuilder = CallAssistantRequest.DynamicVariables.builder();
            dynamicVariables.forEach((k, v) -> varsBuilder.putAdditionalProperty(k, JsonValue.from(v)));
            assistantBuilder.dynamicVariables(varsBuilder.build());
        }

        CallDialParams.Builder builder = CallDialParams.builder()
                .connectionId(properties.connectionId())
                .from(from)
                .to(to)
                .assistant(assistantBuilder.build())
                .record(CallDialParams.Record.RECORD_FROM_ANSWER)
                .recordChannels(CallDialParams.RecordChannels.DUAL)
                .timeoutSecs((int) (properties.callTimeoutSec() > 0 ? properties.callTimeoutSec() : 45L))
                .timeLimitSecs((int) (properties.callTimeLimitSec() > 0 ? properties.callTimeLimitSec() : 600L));

        if (webhookUrl != null && !webhookUrl.isBlank()) {
            builder.webhookUrl(webhookUrl);
        }
        if (properties.machineDetection() != null && !properties.machineDetection().isBlank()) {
            builder.answeringMachineDetection(CallDialParams.AnsweringMachineDetection.of(properties.machineDetection()));
        }

        try {
            CallDialResponse response = client.calls().dial(builder.build());
            CallDialResponse.Data data = response.data().orElseThrow(
                    () -> new IllegalStateException("Telnyx não retornou dados ao iniciar chamada"));
            return new StartedCall(
                    data.callControlId(),
                    data.callLegId(),
                    data.callSessionId(),
                    "queued");
        } catch (RuntimeException e) {
            recordApiError("dial", e);
            throw e;
        }
    }

    @Override
    @Retry(name = "telnyxApi")
    @CircuitBreaker(name = "telnyxApi")
    public List<RecordingInfo> listRecordings(String callControlId) {
        if (callControlId == null || callControlId.isBlank()) {
            return List.of();
        }
        try {
            RecordingListParams params = RecordingListParams.builder()
                    .filter(RecordingListParams.Filter.builder().callControlId(callControlId).build())
                    .build();
            List<RecordingResponseData> recordings = client.recordings().list(params).data();
            return recordings.stream()
                    .map(this::toRecordingInfo)
                    .toList();
        } catch (RuntimeException e) {
            recordApiError("list_recordings", e);
            log.warn("Erro ao listar gravações da chamada {}: {}", callControlId, e.getMessage());
            return List.of();
        }
    }

    @Override
    @Retry(name = "recordingDownload")
    public byte[] downloadRecording(String mediaUrl) {
        try {
            URI uri = URI.create(mediaUrl);
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                    .uri(uri)
                    .timeout(Duration.ofSeconds(30))
                    .GET();

            if (properties.apiKey() != null && !properties.apiKey().isBlank()
                    && uri.getHost() != null && uri.getHost().contains("telnyx.com")) {
                reqBuilder.header("Authorization", "Bearer " + properties.apiKey());
            }

            HttpResponse<byte[]> response = httpClient.send(reqBuilder.build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() >= 200 && response.statusCode() < 300 && response.body() != null) {
                return response.body();
            }
            throw new IllegalStateException("Download de gravação retornou HTTP " + response.statusCode());
        } catch (Exception e) {
            recordApiError("download_recording", e);
            throw new IllegalStateException("Falha ao baixar gravação em " + mediaUrl, e);
        }
    }

    @Override
    public boolean isHealthy() {
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            return false;
        }
        try {
            client.balance().retrieve();
            return true;
        } catch (Exception e) {
            log.warn("Healthcheck Telnyx falhou: {}", e.getMessage());
            return false;
        }
    }

    private RecordingInfo toRecordingInfo(RecordingResponseData r) {
        String mediaUrl = r.downloadUrls().flatMap(RecordingResponseData.DownloadUrls::mp3).orElse(null);
        return new RecordingInfo(
                r.id().orElse(null),
                mediaUrl,
                r.durationMillis().map(ms -> ms / 1000).orElse(null),
                r.channels().map(RecordingResponseData.Channels::asString).orElse("dual"));
    }

    private void recordApiError(String endpoint, Exception e) {
        meterRegistry.counter("telnyx_api_errors_total",
                "endpoint", endpoint,
                "code", e.getClass().getSimpleName()).increment();
    }
}
