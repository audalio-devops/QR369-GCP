package br.com.ia369.atendente.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record CallRecord(
        UUID id,
        String externalRef,
        String callSid,
        String callControlId,
        String callSessionId,
        String conversationId,
        String assistantId,
        String fromNumber,
        String toNumber,
        CallStatus status,
        String telnyxStatus,
        String answeredBy,
        Instant startedAt,
        Instant endedAt,
        Integer durationSec,
        CallCost cost,
        RecordingRef recording,
        String callbackUrl,
        Map<String, String> dynamicVariables,
        int collectionAttempts,
        Instant nextCollectionAt,
        String lastError,
        Instant createdAt,
        Instant updatedAt,
        List<TranscriptLine> transcript,
        String leadStatus,
        String leadClassificationReason,
        String bestContactWindow
) {
    public CallRecord withStatus(CallStatus newStatus, String newTelnyxStatus, Instant now) {
        return new CallRecord(
                id, externalRef, callSid, callControlId, callSessionId, conversationId,
                assistantId, fromNumber, toNumber, newStatus, newTelnyxStatus, answeredBy,
                startedAt, endedAt, durationSec, cost, recording,
                callbackUrl, dynamicVariables, collectionAttempts, nextCollectionAt,
                lastError, createdAt, now, transcript, leadStatus, leadClassificationReason, bestContactWindow
        );
    }

    public CallRecord withCallSid(String newCallSid, String newTelnyxStatus, Instant now) {
        return new CallRecord(
                id, externalRef, newCallSid, callControlId, callSessionId, conversationId,
                assistantId, fromNumber, toNumber, status, newTelnyxStatus, answeredBy,
                startedAt, endedAt, durationSec, cost, recording,
                callbackUrl, dynamicVariables, collectionAttempts, nextCollectionAt,
                lastError, createdAt, now, transcript, leadStatus, leadClassificationReason, bestContactWindow
        );
    }

    public CallRecord withConversationId(String newConversationId, String newCallControlId, String newCallSessionId, Instant now) {
        return new CallRecord(
                id, externalRef, callSid,
                newCallControlId != null ? newCallControlId : callControlId,
                newCallSessionId != null ? newCallSessionId : callSessionId,
                newConversationId != null ? newConversationId : conversationId,
                assistantId, fromNumber, toNumber, status, telnyxStatus, answeredBy,
                startedAt, endedAt, durationSec, cost, recording,
                callbackUrl, dynamicVariables, collectionAttempts, nextCollectionAt,
                lastError, createdAt, now, transcript, leadStatus, leadClassificationReason, bestContactWindow
        );
    }

    public CallRecord withRecording(RecordingRef newRecording, Instant now) {
        return new CallRecord(
                id, externalRef, callSid, callControlId, callSessionId, conversationId,
                assistantId, fromNumber, toNumber, status, telnyxStatus, answeredBy,
                startedAt, endedAt, durationSec, cost, newRecording,
                callbackUrl, dynamicVariables, collectionAttempts, nextCollectionAt,
                lastError, createdAt, now, transcript, leadStatus, leadClassificationReason, bestContactWindow
        );
    }

    public CallRecord withCollectedData(
            CallStatus finalStatus,
            CallCost newCost,
            List<TranscriptLine> newTranscript,
            int newAttempts,
            Instant newNextCollectionAt,
            String newLastError,
            Instant now
    ) {
        return new CallRecord(
                id, externalRef, callSid, callControlId, callSessionId, conversationId,
                assistantId, fromNumber, toNumber, finalStatus, telnyxStatus, answeredBy,
                startedAt, endedAt, durationSec,
                newCost != null ? newCost : cost,
                recording, callbackUrl, dynamicVariables,
                newAttempts, newNextCollectionAt, newLastError,
                createdAt, now,
                newTranscript != null ? newTranscript : transcript,
                leadStatus, leadClassificationReason, bestContactWindow
        );
    }

    public CallRecord withLeadClassification(String newLeadStatus, String newReason, String newBestContactWindow, Instant now) {
        return new CallRecord(
                id, externalRef, callSid, callControlId, callSessionId, conversationId,
                assistantId, fromNumber, toNumber, status, telnyxStatus, answeredBy,
                startedAt, endedAt, durationSec, cost, recording,
                callbackUrl, dynamicVariables, collectionAttempts, nextCollectionAt,
                lastError, createdAt, now, transcript,
                newLeadStatus, newReason, newBestContactWindow
        );
    }
}
