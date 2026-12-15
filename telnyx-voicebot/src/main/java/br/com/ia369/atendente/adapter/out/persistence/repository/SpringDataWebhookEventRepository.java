package br.com.ia369.atendente.adapter.out.persistence.repository;

import br.com.ia369.atendente.adapter.out.persistence.entity.WebhookEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface SpringDataWebhookEventRepository extends JpaRepository<WebhookEventEntity, UUID> {

    boolean existsByEventKey(String eventKey);

    Optional<WebhookEventEntity> findByEventKey(String eventKey);
}

