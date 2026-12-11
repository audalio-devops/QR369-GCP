package br.com.ia369.atendente.application;

import br.com.ia369.atendente.domain.model.CallRecord;
import br.com.ia369.atendente.domain.model.CallStatus;
import br.com.ia369.atendente.domain.port.CallRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

@Service
public class HandleCallStatusUseCase {

    private static final Logger log = LoggerFactory.getLogger(HandleCallStatusUseCase.class);

    private final CallRepository callRepository;
    private final CollectCallDataUseCase collectCallDataUseCase;
    private final CallProcessingLock callLock;

    public HandleCallStatusUseCase(
            CallRepository callRepository,
            CollectCallDataUseCase collectCallDataUseCase,
            CallProcessingLock callLock
    ) {
        this.callRepository = callRepository;
        this.collectCallDataUseCase = collectCallDataUseCase;
        this.callLock = callLock;
    }

    @Async
    public void handleAnsweredAsync(CallAnsweredCommand command) {
        handleAnswered(command);
    }

    public void handleAnswered(CallAnsweredCommand command) {
        Optional<CallRecord> found = callRepository.findByCallSid(command.callControlId());
        if (found.isEmpty()) {
            log.warn("call.answered recebido para call_control_id desconhecido: {}", command.callControlId());
            return;
        }
        CallRecord existing = found.get();
        callLock.run(existing.id(), () -> {
            CallRecord current = callRepository.findById(existing.id()).orElse(existing);
            if (!(current.status() instanceof CallStatus.Queued) && !(current.status() instanceof CallStatus.Ringing)) {
                return;
            }
            Instant startedAt = command.startTime() != null ? command.startTime() : Instant.now();
            CallRecord updated = current.withStatus(CallStatus.InProgress.INSTANCE, "answered", Instant.now());
            updated = new CallRecord(
                    updated.id(), updated.externalRef(), updated.callSid(), updated.callControlId(),
                    updated.callSessionId(), updated.conversationId(), updated.assistantId(),
                    updated.fromNumber(), updated.toNumber(), updated.status(), updated.telnyxStatus(),
                    updated.answeredBy(), startedAt, updated.endedAt(), updated.durationSec(),
                    updated.cost(), updated.recording(), updated.callbackUrl(), updated.dynamicVariables(),
                    updated.collectionAttempts(), updated.nextCollectionAt(), updated.lastError(),
                    updated.createdAt(), updated.updatedAt(), updated.transcript(),
                    updated.leadStatus(), updated.leadClassificationReason(), updated.bestContactWindow()
            );
            CallRecord saved = callRepository.save(updated);
            try (var ignoredId = MDC.putCloseable("callId", saved.id().toString())) {
                log.info("Chamada atendida (call_control_id={}, startedAt={})", command.callControlId(), startedAt);
            }
        });
    }

    @Async
    public void handleHangupAsync(CallHangupCommand command) {
        handleHangup(command);
    }

    public void handleHangup(CallHangupCommand command) {
        Optional<CallRecord> found = callRepository.findByCallSid(command.callControlId());
        if (found.isEmpty()) {
            log.warn("call.hangup recebido para call_control_id desconhecido: {}", command.callControlId());
            return;
        }
        CallRecord existing = found.get();
        callLock.run(existing.id(), () -> {
            CallRecord current = callRepository.findById(existing.id()).orElse(existing);
            if (current.status().isFinalPackageReady() || current.status() instanceof CallStatus.Collecting) {
                return;
            }

            Instant startTime = command.startTime() != null ? command.startTime() : current.startedAt();
            Instant endedAt = command.occurredAt() != null ? command.occurredAt() : Instant.now();
            Integer durationSec = startTime != null
                    ? (int) Math.max(0, Duration.between(startTime, endedAt).getSeconds())
                    : current.durationSec();

            CallStatus nextStatus = resolveHangupStatus(command.hangupCause());
            if (isUnansweredUnspecified(current.status(), command.hangupCause(), durationSec)) {
                // Desligada sem causa informada, sem evento de atendimento e quase sem duração:
                // não há gravação nem transcrição a esperar (evita ~25 min de coleta inútil).
                nextStatus = CallStatus.NoAnswer.INSTANCE;
            }

            CallRecord updated = new CallRecord(
                    current.id(), current.externalRef(), current.callSid(), current.callControlId(),
                    current.callSessionId(), current.conversationId(), current.assistantId(),
                    current.fromNumber(), current.toNumber(), nextStatus, command.hangupCause(),
                    current.answeredBy(), startTime != null ? startTime : current.startedAt(), endedAt, durationSec,
                    current.cost(), current.recording(), current.callbackUrl(), current.dynamicVariables(),
                    current.collectionAttempts(), Instant.now(), current.lastError(),
                    current.createdAt(), Instant.now(), current.transcript(),
                    current.leadStatus(), current.leadClassificationReason(), current.bestContactWindow()
            );
            CallRecord saved = callRepository.save(updated);
            try (var ignoredId = MDC.putCloseable("callId", saved.id().toString())) {
                log.info("Chamada finalizada (call_control_id={}, hangupCause={}, durationSec={})",
                        command.callControlId(), command.hangupCause(), durationSec);
            }

            if (saved.status().requiresCollection()) {
                collectCallDataUseCase.collect(saved.id());
            }
        });
    }

    static final int UNSPECIFIED_MAX_DURATION_SEC = 15;

    static boolean isUnansweredUnspecified(CallStatus currentStatus, String hangupCause, Integer durationSec) {
        boolean neverAnswered = currentStatus instanceof CallStatus.Queued
                || currentStatus instanceof CallStatus.Ringing;
        boolean unspecified = hangupCause == null || hangupCause.isBlank()
                || "unspecified".equalsIgnoreCase(hangupCause.trim());
        boolean shortCall = durationSec == null || durationSec <= UNSPECIFIED_MAX_DURATION_SEC;
        return neverAnswered && unspecified && shortCall;
    }

    private CallStatus resolveHangupStatus(String hangupCause) {
        if (hangupCause == null) {
            return CallStatus.Ended.INSTANCE;
        }
        return switch (hangupCause.trim().toLowerCase()) {
            case "user_busy" -> CallStatus.Busy.INSTANCE;
            case "no_answer", "timeout" -> CallStatus.NoAnswer.INSTANCE;
            case "originator_cancel" -> CallStatus.Canceled.INSTANCE;
            case "call_rejected", "not_found" -> CallStatus.Failed.INSTANCE;
            default -> CallStatus.Ended.INSTANCE;
        };
    }

    public record CallAnsweredCommand(String callControlId, Instant startTime) {}

    public record CallHangupCommand(String callControlId, String hangupCause, Instant startTime, Instant occurredAt) {}
}
