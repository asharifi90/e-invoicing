package com.einvoicing.payment.adapter.out.persistence.repository;

import com.einvoicing.payment.adapter.out.persistence.entity.OutboxEventEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OutboxEventJpaRepository extends JpaRepository<OutboxEventEntity, UUID> {

    long countByPublishedAtIsNull();

    @Query("""
            SELECT event FROM OutboxEventEntity event
            WHERE event.publishedAt IS NULL
            ORDER BY event.createdAt ASC
            """)
    List<OutboxEventEntity> findPending(Pageable pageable);

    @Query(value = """
            SELECT * FROM outbox_events
            WHERE published_at IS NULL
            ORDER BY created_at ASC
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<OutboxEventEntity> lockNextBatch(@Param("limit") int limit);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE OutboxEventEntity e
            SET e.publishedAt = :publishedAt
            WHERE e.id IN :ids
            """)
    int markPublishedByIds(@Param("ids") List<UUID> ids, @Param("publishedAt") Instant publishedAt);
}
