package br.com.ia369.atendente.adapter.out.persistence.repository;

import br.com.ia369.atendente.adapter.out.persistence.entity.OutboundNotificationEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface SpringDataOutboundNotificationRepository extends JpaRepository<OutboundNotificationEntity, UUID> {

    @Query("SELECT n FROM OutboundNotificationEntity n WHERE n.status = 'PENDING' AND n.attempts < :maxAttempts AND n.nextAttemptAt <= :now")
    List<OutboundNotificationEntity> findDueNotifications(@Param("now") Instant now, @Param("maxAttempts") int maxAttempts);
}

