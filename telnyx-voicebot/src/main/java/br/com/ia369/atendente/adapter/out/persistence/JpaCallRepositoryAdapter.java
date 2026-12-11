package br.com.ia369.atendente.adapter.out.persistence;

import br.com.ia369.atendente.adapter.out.persistence.entity.CallRecordEntity;
import br.com.ia369.atendente.adapter.out.persistence.entity.TranscriptLineEntity;
import br.com.ia369.atendente.adapter.out.persistence.repository.SpringDataCallRepository;
import br.com.ia369.atendente.domain.model.CallCost;
import br.com.ia369.atendente.domain.model.CallRecord;
import br.com.ia369.atendente.domain.model.CallStatus;
import br.com.ia369.atendente.domain.model.PageResult;
import br.com.ia369.atendente.domain.model.RecordingRef;
import br.com.ia369.atendente.domain.model.TranscriptLine;
import br.com.ia369.atendente.domain.port.CallRepository;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
public class JpaCallRepositoryAdapter implements CallRepository {

    private final SpringDataCallRepository jpaRepository;

    public JpaCallRepositoryAdapter(SpringDataCallRepository jpaRepository) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    @Transactional
    public CallRecord save(CallRecord record) {
        CallRecordEntity entity = jpaRepository.findWithTranscriptById(record.id())
                .orElseGet(CallRecordEntity::new);
        mapToEntity(record, entity);
        CallRecordEntity saved = jpaRepository.save(entity);
        return mapToDomain(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<CallRecord> findById(UUID id) {
        return jpaRepository.findWithTranscriptById(id).map(this::mapToDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<CallRecord> findByCallSid(String callSid) {
        if (callSid == null || callSid.isBlank()) {
            return Optional.empty();
        }
        return jpaRepository.findWithTranscriptByCallSid(callSid).map(this::mapToDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<CallRecord> findByCallSessionId(String callSessionId) {
        if (callSessionId == null || callSessionId.isBlank()) {
            return Optional.empty();
        }
        return jpaRepository.findWithTranscriptByCallSessionId(callSessionId).map(this::mapToDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<CallRecord> findByConversationId(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return Optional.empty();
        }
        return jpaRepository.findWithTranscriptByConversationId(conversationId).map(this::mapToDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<CallRecord> search(String status, String from, String to, String externalRef, int page, int size) {
        Specification<CallRecordEntity> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (status != null && !status.isBlank()) {
                predicates.add(cb.equal(root.get("status"), status.trim().toUpperCase()));
            }
            if (from != null && !from.isBlank()) {
                predicates.add(cb.equal(root.get("fromNumber"), from.trim()));
            }
            if (to != null && !to.isBlank()) {
                predicates.add(cb.equal(root.get("toNumber"), to.trim()));
            }
            if (externalRef != null && !externalRef.isBlank()) {
                predicates.add(cb.equal(root.get("externalRef"), externalRef.trim()));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };

        PageRequest pageable = PageRequest.of(
                Math.max(page, 0),
                Math.min(Math.max(size, 1), 100),
                Sort.by(Sort.Direction.DESC, "createdAt")
        );
        Page<CallRecordEntity> result = jpaRepository.findAll(spec, pageable);
        List<CallRecord> content = result.getContent().stream()
                .map(entity -> mapToDomain(entity, false))
                .toList();
        return new PageResult<>(content, result.getNumber(), result.getSize(), result.getTotalElements(), result.getTotalPages());
    }

    @Override
    @Transactional(readOnly = true)
    public List<CallRecord> findStuckCalls(Instant startedBefore) {
        return jpaRepository.findStuckCalls(startedBefore).stream()
                .map(entity -> mapToDomain(entity, false))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<CallRecord> findCallsPendingCollection(int maxAttempts, Instant now) {
        return jpaRepository.findCallsPendingCollection(maxAttempts, now).stream()
                .map(this::mapToDomain)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<CallRecord> findExpiredCalls(Instant createdBefore) {
        return jpaRepository.findByCreatedAtBefore(createdBefore).stream()
                .map(entity -> mapToDomain(entity, false))
                .toList();
    }

    @Override
    @Transactional
    public int deleteByIds(List<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        jpaRepository.deleteAllByIdInBatch(ids);
        return ids.size();
    }

    private void mapToEntity(CallRecord domain, CallRecordEntity entity) {
        entity.setId(domain.id());
        entity.setExternalRef(domain.externalRef());
        entity.setCallSid(domain.callSid());
        entity.setCallControlId(domain.callControlId());
        entity.setCallSessionId(domain.callSessionId());
        entity.setConversationId(domain.conversationId());
        entity.setAssistantId(domain.assistantId());
        entity.setFromNumber(domain.fromNumber());
        entity.setToNumber(domain.toNumber());
        entity.setStatus(domain.status().code());
        entity.setTelnyxStatus(domain.telnyxStatus());
        entity.setAnsweredBy(domain.answeredBy());
        entity.setStartedAt(domain.startedAt());
        entity.setEndedAt(domain.endedAt());
        entity.setDurationSec(domain.durationSec());

        if (domain.cost() != null) {
            entity.setCostTotal(domain.cost().total());
            entity.setCostCurrency(domain.cost().currency());
            entity.setCostTelephony(domain.cost().telephony());
            entity.setCostAi(domain.cost().ai());
            entity.setCostStatus(domain.cost().status());
            entity.setCostBreakdown(domain.cost().breakdown());
        }

        if (domain.recording() != null) {
            entity.setRecordingKey(domain.recording().storageKey());
            entity.setRecordingDurationSec(domain.recording().durationSec());
            entity.setRecordingChannels(domain.recording().channels());
            entity.setRecordingSourceSid(domain.recording().sourceSid());
        }

        entity.setCallbackUrl(domain.callbackUrl());
        entity.setDynamicVariables(domain.dynamicVariables());
        entity.setCollectionAttempts(domain.collectionAttempts());
        entity.setNextCollectionAt(domain.nextCollectionAt());
        entity.setLastError(domain.lastError());
        entity.setCreatedAt(domain.createdAt());
        entity.setUpdatedAt(domain.updatedAt());
        entity.setLeadStatus(domain.leadStatus());
        entity.setLeadClassificationReason(domain.leadClassificationReason());
        entity.setBestContactWindow(domain.bestContactWindow());

        if (domain.transcript() != null) {
            entity.getTranscriptLines().clear();
            for (TranscriptLine line : domain.transcript()) {
                TranscriptLineEntity lineEntity = new TranscriptLineEntity();
                lineEntity.setId(UUID.randomUUID());
                lineEntity.setCall(entity);
                lineEntity.setSeq(line.seq());
                lineEntity.setRole(line.role());
                lineEntity.setText(line.text() != null ? line.text() : "");
                lineEntity.setSpokenAt(line.spokenAt());
                lineEntity.setRaw(line.raw());
                entity.getTranscriptLines().add(lineEntity);
            }
        }
    }

    private CallRecord mapToDomain(CallRecordEntity entity) {
        return mapToDomain(entity, true);
    }

    private CallRecord mapToDomain(CallRecordEntity entity, boolean includeTranscript) {
        CallCost cost = (entity.getCostStatus() != null || entity.getCostTotal() != null)
                ? new CallCost(
                entity.getCostTotal(),
                entity.getCostCurrency(),
                entity.getCostTelephony(),
                entity.getCostAi(),
                entity.getCostStatus(),
                entity.getCostBreakdown() != null ? entity.getCostBreakdown() : Map.of())
                : null;

        RecordingRef recording = entity.getRecordingKey() != null
                ? new RecordingRef(
                entity.getRecordingKey(),
                entity.getRecordingDurationSec(),
                entity.getRecordingChannels(),
                entity.getRecordingSourceSid())
                : null;

        List<TranscriptLine> transcript = includeTranscript
                ? entity.getTranscriptLines().stream()
                .map(line -> new TranscriptLine(
                        line.getSeq(),
                        line.getRole(),
                        line.getText(),
                        line.getSpokenAt(),
                        line.getRaw() != null ? line.getRaw() : Map.of()))
                .toList()
                : List.of();

        return new CallRecord(
                entity.getId(),
                entity.getExternalRef(),
                entity.getCallSid(),
                entity.getCallControlId(),
                entity.getCallSessionId(),
                entity.getConversationId(),
                entity.getAssistantId(),
                entity.getFromNumber(),
                entity.getToNumber(),
                CallStatus.fromCode(entity.getStatus()),
                entity.getTelnyxStatus(),
                entity.getAnsweredBy(),
                entity.getStartedAt(),
                entity.getEndedAt(),
                entity.getDurationSec(),
                cost,
                recording,
                entity.getCallbackUrl(),
                entity.getDynamicVariables() != null ? entity.getDynamicVariables() : Map.of(),
                entity.getCollectionAttempts(),
                entity.getNextCollectionAt(),
                entity.getLastError(),
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                transcript,
                entity.getLeadStatus(),
                entity.getLeadClassificationReason(),
                entity.getBestContactWindow()
        );
    }
}

