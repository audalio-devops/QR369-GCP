package br.com.ia369.atendente.domain.port;

import java.util.List;
import java.util.Map;

public interface TelephonyGateway {

    StartedCall startAiCall(
            String from,
            String to,
            String assistantId,
            Map<String, String> dynamicVariables,
            String webhookUrl
    );

    List<RecordingInfo> listRecordings(String callControlId);

    byte[] downloadRecording(String mediaUrl);

    boolean isHealthy();

    record StartedCall(String callControlId, String callLegId, String callSessionId, String status) {}

    record RecordingInfo(
            String id,
            String mediaUrl,
            Integer durationSec,
            String channels
    ) {}
}
