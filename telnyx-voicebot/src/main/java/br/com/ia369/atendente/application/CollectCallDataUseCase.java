package br.com.ia369.atendente.application;

import br.com.ia369.atendente.config.AtendenteProperties;
import br.com.ia369.atendente.domain.model.CallCost;
import br.com.ia369.atendente.domain.model.CallRecord;
import br.com.ia369.atendente.domain.model.CallStatus;
import br.com.ia369.atendente.domain.model.RecordingRef;
import br.com.ia369.atendente.domain.model.TranscriptLine;
import br.com.ia369.atendente.domain.port.CallArchiveWriter;
import br.com.ia369.atendente.domain.port.CallRepository;
import br.com.ia369.atendente.domain.port.ConversationGateway;
import br.com.ia369.atendente.domain.port.CostGateway;
import br.com.ia369.atendente.domain.port.LeadAlertNotifier;
import br.com.ia369.atendente.domain.port.LeadClassifierGateway;
import br.com.ia369.atendente.domain.port.RecordingStorage;
import br.com.ia369.atendente.domain.port.ResultNotifier;
import br.com.ia369.atendente.domain.port.TelephonyGateway;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class CollectCallDataUseCase {

    private static final Logger log = LoggerFactory.getLogger(CollectCallDataUseCase.class);
    private static final int[] BACKOFF_SECONDS = {15, 30, 60, 120, 300, 300, 600, 600};

    private final CallRepository callRepository;
    private final TelephonyGateway telephonyGateway;
    private final ConversationGateway conversationGateway;
    private final CostGateway costGateway;
    private final RecordingStorage recordingStorage;
    private final ResultNotifier resultNotifier;
    private final CallArchiveWriter callArchiveWriter;
    private final LeadClassifierGateway leadClassifierGateway;
    private final LeadAlertNotifier leadAlertNotifier;
    private final AtendenteProperties properties;
    private final CallProcessingLock callLock;
    private final MeterRegistry meterRegistry;
    private final Counter recordingDownloadFailuresCounter;
    private final Timer collectionDurationTimer;

    public CollectCallDataUseCase(
            CallRepository callRepository,
            TelephonyGateway telephonyGateway,
            ConversationGateway conversationGateway,
            CostGateway costGateway,
            RecordingStorage recordingStorage,
            ResultNotifier resultNotifier,
            CallArchiveWriter callArchiveWriter,
            LeadClassifierGateway leadClassifierGateway,
            LeadAlertNotifier leadAlertNotifier,
            AtendenteProperties properties,
            CallProcessingLock callLock,
            MeterRegistry meterRegistry,
            Counter recordingDownloadFailuresCounter,
            Timer collectionDurationTimer
    ) {
        this.callRepository = callRepository;
        this.telephonyGateway = telephonyGateway;
        this.conversationGateway = conversationGateway;
        this.costGateway = costGateway;
        this.recordingStorage = recordingStorage;
        this.resultNotifier = resultNotifier;
        this.callArchiveWriter = callArchiveWriter;
        this.leadClassifierGateway = leadClassifierGateway;
        this.leadAlertNotifier = leadAlertNotifier;
        this.properties = properties;
        this.callLock = callLock;
        this.meterRegistry = meterRegistry;
        this.recordingDownloadFailuresCounter = recordingDownloadFailuresCounter;
        this.collectionDurationTimer = collectionDurationTimer;
    }

    public CallRecord collect(UUID callId) {
        return callLock.execute(callId, () -> doCollect(callId));
    }

    private CallRecord doCollect(UUID callId) {
        Optional<CallRecord> opt = callRepository.findById(callId);
        if (opt.isEmpty()) {
            return null;
        }
        CallRecord call = opt.get();
        if (call.status() instanceof CallStatus.Completed) {
            return call;
        }

        Timer.Sample sample = Timer.start(meterRegistry);
        try (var ignoredId = MDC.putCloseable("callId", call.id().toString());
             var ignoredSid = MDC.putCloseable("callControlId", String.valueOf(call.callSid()))) {

            int attempt = call.collectionAttempts() + 1;
            String lastError = null;

            // 1. Fallback para gravação caso o webhook call.recording.saved ainda não tenha chegado
            boolean answered = wasAnswered(call);
            if (call.recording() == null && answered) {
                call = tryFallbackRecordingDownload(call);
            }

            // 2. Transcrição turno a turno (já vinculada via webhooks de conversa nativos)
            List<TranscriptLine> transcript = call.transcript();
            if (call.conversationId() != null && !call.conversationId().isBlank()) {
                List<TranscriptLine> fetched = conversationGateway.listMessages(call.conversationId());
                if (!fetched.isEmpty()) {
                    transcript = fetched;
                }
            } else if (answered) {
                Optional<ConversationGateway.ConversationInfo> convInfo = conversationGateway
                        .findConversationByCallControlId(call.callSid());
                if (convInfo.isEmpty()) {
                    convInfo = conversationGateway.findConversationByEndUserAndWindow(
                            call.toNumber(), call.createdAt(), Instant.now());
                }
                if (convInfo.isPresent()) {
                    call = call.withConversationId(
                            convInfo.get().conversationId(), convInfo.get().callControlId(),
                            convInfo.get().callSessionId(), Instant.now());
                    List<TranscriptLine> fetched = conversationGateway.listMessages(convInfo.get().conversationId());
                    if (!fetched.isEmpty()) {
                        transcript = fetched;
                    }
                }
            }

            // 3. Custo oficial via Session Analysis
            CallCost cost = call.cost();
            if (call.callSessionId() != null && !call.callSessionId().isBlank()) {
                Optional<CallCost> fetchedCost = costGateway.fetchSessionCost(call.callSessionId());
                if (fetchedCost.isPresent()) {
                    cost = fetchedCost.get();
                }
            }

            // 4. Avaliar completude dos artefatos
            boolean hasRecording = call.recording() != null && call.recording().storageKey() != null;
            boolean hasTranscript = transcript != null && !transcript.isEmpty();
            boolean hasFinalCost = cost != null && "FINAL".equals(cost.status());

            // Chamadas não atendidas (busy/no-answer/failed/canceled) não têm gravação nem
            // transcrição a esperar; o custo residual de toque é secundário para este pacote.
            boolean complete = !answered || (hasRecording && hasTranscript && hasFinalCost);

            int maxAttempts = properties.collection() != null && properties.collection().maxAttempts() > 0
                    ? properties.collection().maxAttempts()
                    : 8;
            long maxWaitMin = properties.collection() != null && properties.collection().maxWaitMin() > 0
                    ? properties.collection().maxWaitMin()
                    : 30L;

            Instant referenceStart = call.createdAt() != null ? call.createdAt() : Instant.now();
            boolean expiredWindow = attempt >= 2 && Duration.between(referenceStart, Instant.now()).toMinutes() >= maxWaitMin;
            boolean exhausted = attempt >= maxAttempts || expiredWindow;

            CallStatus nextStatus;
            Instant nextCollectionAt = null;
            if (complete) {
                nextStatus = CallStatus.Completed.INSTANCE;
            } else if (exhausted) {
                nextStatus = CallStatus.Partial.INSTANCE;
                lastError = buildMissingReason(answered, hasRecording, hasTranscript, hasFinalCost);
            } else {
                nextStatus = CallStatus.Collecting.INSTANCE;
                int delaySec = BACKOFF_SECONDS[Math.min(attempt - 1, BACKOFF_SECONDS.length - 1)];
                nextCollectionAt = Instant.now().plusSeconds(delaySec);
                lastError = buildMissingReason(answered, hasRecording, hasTranscript, hasFinalCost);
            }

            CallRecord withCollected = call.withCollectedData(
                    nextStatus,
                    cost,
                    transcript,
                    attempt,
                    nextCollectionAt,
                    lastError,
                    Instant.now()
            );

            if (nextStatus.isFinalPackageReady() && hasTranscript) {
                Optional<LeadClassifierGateway.Classification> classification = leadClassifierGateway.classify(transcript);
                if (classification.isPresent()) {
                    LeadClassifierGateway.Classification c = classification.get();
                    withCollected = withCollected.withLeadClassification(
                            c.leadStatus(), c.reason(), c.bestContactWindow(), Instant.now());
                    log.info("Lead classificado como {} ({})", c.leadStatus(), c.bestContactWindow());
                    if ("HOT".equals(c.leadStatus())) {
                        leadAlertNotifier.notifyHotLead(withCollected);
                    }
                }
            }

            CallRecord saved = callRepository.save(withCollected);

            if (nextStatus.isFinalPackageReady()) {
                meterRegistry.counter("calls_completed_total", "status", nextStatus.code()).increment();
                if (cost != null && cost.total() != null) {
                    meterRegistry.counter("call_cost_usd_sum").increment(cost.total().doubleValue());
                }
                callArchiveWriter.writeFinalPackage(saved);
                resultNotifier.enqueueNotification(saved);
                log.info("Pacote da chamada finalizado com status {} (tentativas={}, linhas={}, recording={})",
                        nextStatus.code(), attempt, transcript != null ? transcript.size() : 0, hasRecording);
            } else {
                log.info("Coleta parcial (tentativa {}/{}), nova tentativa em {}: {}",
                        attempt, maxAttempts, nextCollectionAt, lastError);
            }

            return saved;
        } finally {
            sample.stop(collectionDurationTimer);
        }
    }

    private CallRecord tryFallbackRecordingDownload(CallRecord call) {
        try {
            List<TelephonyGateway.RecordingInfo> recordings = telephonyGateway.listRecordings(call.callSid());
            for (TelephonyGateway.RecordingInfo rec : recordings) {
                if (rec.mediaUrl() != null && !rec.mediaUrl().isBlank()) {
                    byte[] bytes = telephonyGateway.downloadRecording(rec.mediaUrl());
                    String storageKey = recordingStorage.store(call.id(), call.toNumber(), call.startedAt(), bytes, "audio/mpeg");
                    RecordingRef ref = new RecordingRef(storageKey, rec.durationSec(), rec.channels(), rec.id());
                    return callRepository.save(call.withRecording(ref, Instant.now()));
                }
            }
        } catch (Exception e) {
            recordingDownloadFailuresCounter.increment();
            log.warn("Fallback de download de gravação falhou para callControlId={}: {}", call.callSid(), e.getMessage());
        }
        return call;
    }

    private boolean wasAnswered(CallRecord call) {
        return !(call.status() instanceof CallStatus.NoAnswer
                || call.status() instanceof CallStatus.Busy
                || call.status() instanceof CallStatus.Failed
                || call.status() instanceof CallStatus.Canceled);
    }

    private String buildMissingReason(
            boolean answered,
            boolean hasRecording,
            boolean hasTranscript,
            boolean hasFinalCost
    ) {
        StringBuilder sb = new StringBuilder("Aguardando: ");
        if (answered && !hasRecording) sb.append("gravação_mp3 ");
        if (answered && !hasTranscript) sb.append("transcrição ");
        if (!hasFinalCost) sb.append("custo_final ");
        return sb.toString().trim();
    }
}
