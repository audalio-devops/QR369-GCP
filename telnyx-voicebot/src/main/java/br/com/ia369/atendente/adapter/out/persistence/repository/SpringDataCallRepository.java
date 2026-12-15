package br.com.ia369.atendente.adapter.out.persistence.repository;

import br.com.ia369.atendente.adapter.out.persistence.entity.CallRecordEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SpringDataCallRepository
        extends JpaRepository<CallRecordEntity, UUID>, JpaSpecificationExecutor<CallRecordEntity> {

    @Query("SELECT c FROM CallRecordEntity c LEFT JOIN FETCH c.transcriptLines WHERE c.id = :id")
    Optional<CallRecordEntity> findWithTranscriptById(@Param("id") UUID id);

    @Query("SELECT c FROM CallRecordEntity c LEFT JOIN FETCH c.transcriptLines WHERE c.callSid = :callSid")
    Optional<CallRecordEntity> findWithTranscriptByCallSid(@Param("callSid") String callSid);

    @Query("SELECT c FROM CallRecordEntity c LEFT JOIN FETCH c.transcriptLines WHERE c.conversationId = :conversationId")
    Optional<CallRecordEntity> findWithTranscriptByConversationId(@Param("conversationId") String conversationId);

    @Query("SELECT c FROM CallRecordEntity c LEFT JOIN FETCH c.transcriptLines WHERE c.callSessionId = :callSessionId")
    Optional<CallRecordEntity> findWithTranscriptByCallSessionId(@Param("callSessionId") String callSessionId);

    @Query("SELECT c FROM CallRecordEntity c WHERE c.status IN ('QUEUED', 'RINGING', 'IN_PROGRESS') AND c.createdAt < :startedBefore")
    List<CallRecordEntity> findStuckCalls(@Param("startedBefore") Instant startedBefore);

    @Query("SELECT c FROM CallRecordEntity c LEFT JOIN FETCH c.transcriptLines " +
            "WHERE c.status IN ('ENDED', 'COLLECTING', 'NO_ANSWER', 'BUSY', 'FAILED', 'CANCELED') " +
            "AND c.collectionAttempts < :maxAttempts " +
            "AND (c.nextCollectionAt IS NULL OR c.nextCollectionAt <= :now)")
    List<CallRecordEntity> findCallsPendingCollection(@Param("maxAttempts") int maxAttempts, @Param("now") Instant now);

    List<CallRecordEntity> findByCreatedAtBefore(Instant createdBefore);
}

