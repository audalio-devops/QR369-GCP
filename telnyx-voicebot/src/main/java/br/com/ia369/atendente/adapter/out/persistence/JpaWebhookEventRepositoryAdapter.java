package br.com.ia369.atendente.adapter.out.persistence;

import br.com.ia369.atendente.adapter.out.persistence.entity.WebhookEventEntity;
import br.com.ia369.atendente.adapter.out.persistence.repository.SpringDataWebhookEventRepository;
import br.com.ia369.atendente.domain.port.WebhookEventRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Repository
public class JpaWebhookEventRepositoryAdapter implements WebhookEventRepository {

    private final SpringDataWebhookEventRepository jpaRepository;

    public JpaWebhookEventRepositoryAdapter(SpringDataWebhookEventRepository jpaRepository) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    @Transactional
    public boolean registerIfNew(String source, String eventKey, String payloadJson) {
        if (jpaRepository.existsByEventKey(eventKey)) {
            return false;
        }
        try {
            WebhookEventEntity entity = new WebhookEventEntity();
            entity.setId(UUID.randomUUID());
            entity.setSource(source);
            entity.setEventKey(eventKey);
            entity.setPayload(payloadJson);
            entity.setReceivedAt(Instant.now());
            jpaRepository.saveAndFlush(entity);
            return true;
        } catch (DataIntegrityViolationException e) {
            return false;
        }
    }

    @Override
    @Transactional
    public void markProcessed(String eventKey) {
        jpaRepository.findByEventKey(eventKey).ifPresent(entity -> {
            entity.setProcessedAt(Instant.now());
            jpaRepository.save(entity);
        });
    }
}

