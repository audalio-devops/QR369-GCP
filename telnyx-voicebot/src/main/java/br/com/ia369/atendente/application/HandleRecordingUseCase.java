package br.com.ia369.atendente.application;

import br.com.ia369.atendente.domain.model.CallRecord;
import br.com.ia369.atendente.domain.model.CallStatus;
import br.com.ia369.atendente.domain.model.RecordingRef;
import br.com.ia369.atendente.domain.port.CallRepository;
import br.com.ia369.atendente.domain.port.RecordingStorage;
import br.com.ia369.atendente.domain.port.TelephonyGateway;
import io.micrometer.core.instrument.Counter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

@Service
public class HandleRecordingUseCase {

    private static final Logger log = LoggerFactory.getLogger(HandleRecordingUseCase.class);

    private final CallRepository callRepository;
    private final TelephonyGateway telephonyGateway;
    private final RecordingStorage recordingStorage;
    private final CollectCallDataUseCase collectCallDataUseCase;
    private final CallProcessingLock callLock;
    private final Counter recordingDownloadFailuresCounter;

    public HandleRecordingUseCase(
            CallRepository callRepository,
            TelephonyGateway telephonyGateway,
            RecordingStorage recordingStorage,
            CollectCallDataUseCase collectCallDataUseCase,
            CallProcessingLock callLock,
            Counter recordingDownloadFailuresCounter
    ) {
        this.callRepository = callRepository;
        this.telephonyGateway = telephonyGateway;
        this.recordingStorage = recordingStorage;
        this.collectCallDataUseCase = collectCallDataUseCase;
        this.callLock = callLock;
        this.recordingDownloadFailuresCounter = recordingDownloadFailuresCounter;
    }

    @Async
    public void handleAsync(RecordingSavedCommand command) {
        handle(command);
    }

    public void handle(RecordingSavedCommand command) {
        if (command.mediaUrl() == null || command.mediaUrl().isBlank()) {
            log.debug("call.recording.saved sem mp3 para call_session_id={}", command.callSessionId());
            return;
        }

        Optional<CallRecord> found = callRepository.findByCallSessionId(command.callSessionId());
        if (found.isEmpty()) {
            log.warn("call.recording.saved recebido para call_session_id desconhecido: {}", command.callSessionId());
            return;
        }

        CallRecord call = found.get();
        try (var ignoredId = MDC.putCloseable("callId", call.id().toString())) {
            callLock.run(call.id(), () -> downloadAndStore(call.id(), command));
        }
    }

    /**
     * Roda inteiramente sob a trava por callId (reentrante com a de CollectCallDataUseCase)
     * para que o download/upload da gravação nunca aconteça em paralelo com o fallback de
     * coleta — ambos checam "já existe gravação?" antes de baixar, não só antes de salvar.
     */
    private void downloadAndStore(java.util.UUID callId, RecordingSavedCommand command) {
        CallRecord current = callRepository.findById(callId).orElse(null);
        if (current == null) {
            return;
        }
        if (current.recording() != null && current.recording().storageKey() != null) {
            log.debug("Gravação já armazenada para callId={}", current.id());
            return;
        }
        try {
            byte[] audioBytes = telephonyGateway.downloadRecording(command.mediaUrl());
            String storageKey = recordingStorage.store(
                    current.id(), current.toNumber(), current.startedAt(), audioBytes, "audio/mpeg");

            Integer durationSec = (command.startedAt() != null && command.endedAt() != null)
                    ? (int) Math.max(0, Duration.between(command.startedAt(), command.endedAt()).getSeconds())
                    : null;
            RecordingRef ref = new RecordingRef(storageKey, durationSec, command.channels(), null);

            CallRecord saved = callRepository.save(current.withRecording(ref, Instant.now()));
            log.info("Gravação MP3 baixada e persistida com sucesso (storageKey={}, bytes={})",
                    storageKey, audioBytes.length);
            if (saved.status().requiresCollection() || saved.status() instanceof CallStatus.Partial) {
                collectCallDataUseCase.collect(saved.id());
            }
        } catch (Exception e) {
            recordingDownloadFailuresCounter.increment();
            log.error("Falha ao baixar gravação para callId={}: {}", current.id(), e.getMessage());
        }
    }

    public record RecordingSavedCommand(
            String callSessionId,
            String mediaUrl,
            Instant startedAt,
            Instant endedAt,
            String channels
    ) {}
}
