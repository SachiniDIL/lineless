package com.lineless.queue_service.repository;

import com.lineless.queue_service.entity.QueueEntry;
import com.lineless.queue_service.enums.QueueEntryStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface QueueEntryRepository extends JpaRepository<QueueEntry, UUID> {

    List<QueueEntry> findBySessionIdOrderByTicketNumberAsc(UUID sessionId);

    List<QueueEntry> findBySessionIdAndCustomerUserIdOrderByTicketNumberAsc(
            UUID sessionId,
            UUID customerUserId
    );

    Optional<QueueEntry> findFirstBySessionIdAndCustomerUserIdAndStatusInOrderByTicketNumberAsc(
            UUID sessionId,
            UUID customerUserId,
            Collection<QueueEntryStatus> statuses
    );

    long countBySessionIdAndStatusIn(
            UUID sessionId,
            Collection<QueueEntryStatus> statuses
    );

    List<QueueEntry> findBySessionIdAndStatusIn(
            UUID sessionId,
            Collection<QueueEntryStatus> statuses
    );

    Optional<QueueEntry> findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
            UUID sessionId,
            QueueEntryStatus status
    );

    Optional<QueueEntry> findByIdAndSessionId(UUID id, UUID sessionId);

    @Query("""
            select e.session.id as sessionId, count(e) as occupiedPlaces
            from QueueEntry e
            where e.session.id in :sessionIds and e.status in :statuses
            group by e.session.id
            """)
    List<SessionOccupiedPlaces> findOccupiedPlacesBySessionIdsAndStatusIn(
            @Param("sessionIds") Collection<UUID> sessionIds,
            @Param("statuses") Collection<QueueEntryStatus> statuses
    );

    interface SessionOccupiedPlaces {
        UUID getSessionId();

        Long getOccupiedPlaces();
    }
}
