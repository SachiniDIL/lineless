package com.lineless.queue_service.service;

import com.lineless.queue_service.dto.responses.QueueSessionDiscoveryResponse;
import com.lineless.queue_service.entity.OutboxEvent;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.entity.QueueEntry;
import com.lineless.queue_service.entity.QueueOperation;
import com.lineless.queue_service.entity.QueueSession;
import com.lineless.queue_service.entity.SessionOperation;
import com.lineless.queue_service.enums.QueueEntryStatus;
import com.lineless.queue_service.enums.QueueOperationType;
import com.lineless.queue_service.enums.QueueSessionStatus;
import com.lineless.queue_service.enums.SessionOperationType;
import com.lineless.queue_service.exception.QueueNotFoundException;
import com.lineless.queue_service.exception.QueueValidationCategory;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.repository.OutboxEventRepository;
import com.lineless.queue_service.repository.QueueEntryRepository;
import com.lineless.queue_service.repository.QueueOperationRepository;
import com.lineless.queue_service.repository.QueueRepository;
import com.lineless.queue_service.repository.QueueSessionRepository;
import com.lineless.queue_service.repository.SessionOperationRepository;
import org.hibernate.exception.ConstraintViolationException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.ZoneId;
import java.time.zone.ZoneRulesException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class QueueSessionService {

    private static final List<QueueEntryStatus> ACTIVE_ENTRY_STATUSES = List.of(
            QueueEntryStatus.WAITING,
            QueueEntryStatus.CALLED
    );

    private final QueueSessionRepository queueSessionRepository;
    private final QueueRepository queueRepository;
    private final QueueEntryRepository queueEntryRepository;
    private final QueueOperationRepository queueOperationRepository;
    private final SessionOperationRepository sessionOperationRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final AdministratorAuthorizationService administratorAuthorizationService;

    @Transactional(readOnly = true)
    public List<QueueSessionDiscoveryResponse> getSessionsVisibleToUser(
            UUID queueId,
            LocalDate fromDate,
            LocalDate toDate
    ) {
        requireId(queueId, "queue ID");
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new QueueValidationException("fromDate must be on or before toDate");
        }

        Queue queue = queueRepository.findById(queueId)
                .orElseThrow(() -> new QueueNotFoundException(queueId));
        if (!queue.isActive()) {
            throw new QueueNotFoundException(queueId);
        }

        List<QueueSession> sessions = findSessions(queueId, fromDate, toDate);
        if (sessions.isEmpty()) {
            return List.of();
        }

        List<UUID> sessionIds = sessions.stream().map(QueueSession::getId).toList();
        Map<UUID, Long> occupiedPlacesBySession = new HashMap<>();
        queueEntryRepository.findOccupiedPlacesBySessionIdsAndStatusIn(
                sessionIds,
                ACTIVE_ENTRY_STATUSES
        ).forEach(result -> occupiedPlacesBySession.put(
                result.getSessionId(),
                result.getOccupiedPlaces()
        ));

        return sessions.stream()
                .map(session -> toDiscoveryResponse(
                        session,
                        occupiedPlacesBySession.getOrDefault(session.getId(), 0L)
                ))
                .toList();
    }

    private List<QueueSession> findSessions(
            UUID queueId,
            LocalDate fromDate,
            LocalDate toDate
    ) {
        if (fromDate != null && toDate != null) {
            return queueSessionRepository.findByQueueIdAndSessionDateBetweenOrderBySessionDateAsc(
                    queueId,
                    fromDate,
                    toDate
            );
        }
        if (fromDate != null) {
            return queueSessionRepository
                    .findByQueueIdAndSessionDateGreaterThanEqualOrderBySessionDateAsc(
                            queueId,
                            fromDate
                    );
        }
        if (toDate != null) {
            return queueSessionRepository
                    .findByQueueIdAndSessionDateLessThanEqualOrderBySessionDateAsc(
                            queueId,
                            toDate
                    );
        }
        return queueSessionRepository.findByQueueIdOrderBySessionDateAsc(queueId);
    }

    private QueueSessionDiscoveryResponse toDiscoveryResponse(
            QueueSession session,
            long occupiedPlaces
    ) {
        return new QueueSessionDiscoveryResponse(
                session.getId(),
                session.getQueue().getId(),
                session.getSessionDate(),
                session.getStatus(),
                session.getScheduledStartAt(),
                session.getCapacity(),
                occupiedPlaces,
                (int) Math.max(0L, session.getCapacity() - occupiedPlaces)
        );
    }

    @Transactional
    public QueueSession openSession(
            UUID queueId,
            UUID actingUserId,
            Collection<? extends GrantedAuthority> authorities,
            LocalDate sessionDate,
            Instant scheduledStartAt
    ) {
        validateActingUser(actingUserId);
        requireId(queueId, "queue ID");
        validateSessionSchedule(sessionDate, scheduledStartAt);
        Instant normalizedScheduledStartAt = scheduledStartAt.truncatedTo(ChronoUnit.MICROS);

        Queue queue = queueRepository.findByIdForUpdate(queueId)
                .orElseThrow(() -> new QueueNotFoundException(queueId));
        administratorAuthorizationService.requireQueueManagement(
                actingUserId,
                authorities,
                queue.getBusiness().getId(),
                queue.getId()
        );

        ZoneId businessZone = resolveBusinessZone(queue);
        if (!normalizedScheduledStartAt.atZone(businessZone).toLocalDate().equals(sessionDate)) {
            throw new QueueValidationException(
                    "Scheduled start time must be on the session's business date"
            );
        }

        if (queueSessionRepository
                .findByQueueIdAndScheduledStartAt(queueId, normalizedScheduledStartAt)
                .isPresent()) {
            throw new QueueValidationException(
                    "A session already exists for this queue and scheduled start time",
                    QueueValidationCategory.CONFLICT
            );
        }

        if (sessionDate.isBefore(LocalDate.now(businessZone))) {
            throw new QueueValidationException("Cannot open a session for a past business date");
        }
        if (!queue.isActive()) {
            throw new QueueValidationException(
                    "Cannot open a session for an inactive queue",
                    QueueValidationCategory.CONFLICT
            );
        }

        return createOpenSession(queue, sessionDate, normalizedScheduledStartAt, actingUserId);
    }

    @Transactional
    public QueueSession pauseSession(
            UUID sessionId,
            UUID actingUserId,
            Collection<? extends GrantedAuthority> authorities
    ) {
        QueueSession session = findAuthorizedSessionForUpdate(sessionId, actingUserId, authorities);
        if (session.getStatus() == QueueSessionStatus.PAUSED) {
            return session;
        }
        requireStatus(session, QueueSessionStatus.OPEN, "pause");

        session.setStatus(QueueSessionStatus.PAUSED);
        return saveTransition(session, actingUserId, SessionOperationType.PAUSED);
    }

    @Transactional
    public QueueSession resumeSession(
            UUID sessionId,
            UUID actingUserId,
            Collection<? extends GrantedAuthority> authorities
    ) {
        QueueSession session = findAuthorizedSessionForUpdate(sessionId, actingUserId, authorities);
        if (session.getStatus() == QueueSessionStatus.OPEN) {
            return session;
        }
        requireStatus(session, QueueSessionStatus.PAUSED, "resume");

        session.setStatus(QueueSessionStatus.OPEN);
        return saveTransition(session, actingUserId, SessionOperationType.RESUMED);
    }

    @Transactional
    public QueueSession closeSession(
            UUID sessionId,
            UUID actingUserId,
            Collection<? extends GrantedAuthority> authorities
    ) {
        QueueSession session = findAuthorizedSessionForUpdate(sessionId, actingUserId, authorities);
        if (session.getStatus() == QueueSessionStatus.CLOSED) {
            return session;
        }
        requireOpenOrPaused(session, "close");

        long activeEntries = queueEntryRepository.countBySessionIdAndStatusIn(
                session.getId(),
                ACTIVE_ENTRY_STATUSES
        );
        if (activeEntries > 0) {
            throw new QueueValidationException(
                    "Cannot close a session while WAITING or CALLED entries remain",
                    QueueValidationCategory.CONFLICT
            );
        }

        session.setStatus(QueueSessionStatus.CLOSED);
        session.setClosedAt(Instant.now());
        return saveTransition(session, actingUserId, SessionOperationType.CLOSED);
    }

    @Transactional
    public QueueSession cancelSession(
            UUID sessionId,
            UUID actingUserId,
            Collection<? extends GrantedAuthority> authorities,
            String cancellationReason
    ) {
        QueueSession session = findAuthorizedSessionForUpdate(sessionId, actingUserId, authorities);
        if (session.getStatus() == QueueSessionStatus.CANCELLED) {
            return session;
        }
        requireOpenOrPaused(session, "cancel");
        if (cancellationReason == null || cancellationReason.isBlank()) {
            throw new QueueValidationException("Cancellation reason is required");
        }

        List<QueueEntry> activeEntries = queueEntryRepository
                .findBySessionIdAndStatusIn(session.getId(), ACTIVE_ENTRY_STATUSES);
        activeEntries.forEach(entry -> entry.setStatus(QueueEntryStatus.CANCELLED));
        queueEntryRepository.saveAll(activeEntries);

        String normalizedReason = cancellationReason.trim();
        List<QueueOperation> entryOperations = activeEntries.stream()
                .map(entry -> createCancellationOperation(
                        entry,
                        actingUserId,
                        normalizedReason
                ))
                .toList();
        queueOperationRepository.saveAll(entryOperations);

        List<OutboxEvent> entryEvents = activeEntries.stream()
                .map(entry -> createEntryCancellationEvent(entry, normalizedReason))
                .toList();
        if (!entryEvents.isEmpty()) {
            outboxEventRepository.saveAll(entryEvents);
        }

        session.setStatus(QueueSessionStatus.CANCELLED);
        session.setCancellationReason(normalizedReason);
        session.setClosedAt(Instant.now());
        return saveTransition(
                session,
                actingUserId,
                SessionOperationType.CANCELLED,
                normalizedReason
        );
    }

    private QueueOperation createCancellationOperation(
            QueueEntry entry,
            UUID actingOwnerUserId,
            String cancellationReason
    ) {
        QueueOperation operation = BeanUtils.instantiateClass(QueueOperation.class);
        operation.setQueueEntry(entry);
        operation.setOperationType(QueueOperationType.CANCELLED);
        operation.setPerformedByUserId(actingOwnerUserId);

        ObjectNode details = JsonNodeFactory.instance.objectNode();
        details.put("cancellationReason", cancellationReason);
        operation.setDetails(details);
        return operation;
    }

    private OutboxEvent createEntryCancellationEvent(
            QueueEntry entry,
            String cancellationReason
    ) {
        ObjectNode payload = JsonNodeFactory.instance.objectNode();
        payload.put("entryId", entry.getId().toString());
        payload.put("sessionId", entry.getSession().getId().toString());
        payload.put("queueId", entry.getSession().getQueue().getId().toString());
        payload.put("customerUserId", entry.getCustomerUserId().toString());
        payload.put("ticketNumber", entry.getTicketNumber());
        payload.put("ticketCode", entry.getTicketCode());
        payload.put("status", QueueEntryStatus.CANCELLED.name());
        payload.put("cancellationReason", cancellationReason);

        OutboxEvent event = BeanUtils.instantiateClass(OutboxEvent.class);
        event.setAggregateType("QueueEntry");
        event.setAggregateId(entry.getId());
        event.setEventType("QUEUE_ENTRY_CANCELLED");
        event.setPayload(payload);
        return event;
    }

    private QueueSession createOpenSession(
            Queue queue,
            LocalDate sessionDate,
            Instant scheduledStartAt,
            UUID actingOwnerUserId
    ) {
        QueueSession session = BeanUtils.instantiateClass(QueueSession.class);
        session.setQueue(queue);
        session.setSessionDate(sessionDate);
        session.setScheduledStartAt(scheduledStartAt);
        session.setCapacity(queue.getMaxCapacity());
        session.setStatus(QueueSessionStatus.OPEN);
        session.setNextTicketNumber(1);
        session.setOpenedAt(Instant.now());

        QueueSession savedSession;
        try {
            savedSession = queueSessionRepository.saveAndFlush(session);
        } catch (DataIntegrityViolationException exception) {
            if (isDuplicateSessionStartConflict(exception)) {
                throw new QueueValidationException(
                        "A session already exists for this queue and scheduled start time",
                        QueueValidationCategory.CONFLICT
                );
            }
            throw exception;
        }
        recordTransition(savedSession, actingOwnerUserId, SessionOperationType.OPENED, null);
        return savedSession;
    }

    private boolean isDuplicateSessionStartConflict(DataIntegrityViolationException exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException constraintViolation
                    && "uq_queue_sessions_queue_start_at".equals(
                            constraintViolation.getConstraintName()
                    )) {
                return true;
            }
        }
        return false;
    }

    private QueueSession saveTransition(
            QueueSession session,
            UUID actingOwnerUserId,
            SessionOperationType operationType
    ) {
        return saveTransition(session, actingOwnerUserId, operationType, null);
    }

    private QueueSession saveTransition(
            QueueSession session,
            UUID actingOwnerUserId,
            SessionOperationType operationType,
            String details
    ) {
        QueueSession savedSession = queueSessionRepository.save(session);
        recordTransition(savedSession, actingOwnerUserId, operationType, details);
        return savedSession;
    }

    private void recordTransition(
            QueueSession session,
            UUID actingOwnerUserId,
            SessionOperationType operationType,
            String details
    ) {
        SessionOperation operation = BeanUtils.instantiateClass(SessionOperation.class);
        operation.setSession(session);
        operation.setOperationType(operationType);
        operation.setPerformedByUserId(actingOwnerUserId);
        if (details != null) {
            ObjectNode operationDetails = JsonNodeFactory.instance.objectNode();
            operationDetails.put("cancellationReason", details);
            operation.setDetails(operationDetails);
        }
        sessionOperationRepository.save(operation);

        OutboxEvent event = BeanUtils.instantiateClass(OutboxEvent.class);
        event.setAggregateType("QueueSession");
        event.setAggregateId(session.getId());
        event.setEventType("QUEUE_SESSION_" + operationType.name());
        event.setPayload(createEventPayload(session, details));
        outboxEventRepository.save(event);
    }

    private ObjectNode createEventPayload(QueueSession session, String details) {
        ObjectNode payload = JsonNodeFactory.instance.objectNode();
        payload.put("sessionId", session.getId().toString());
        payload.put("queueId", session.getQueue().getId().toString());
        payload.put("sessionDate", session.getSessionDate().toString());
        payload.put("status", session.getStatus().name());
        payload.put("capacity", session.getCapacity());
        if (details != null) {
            payload.put("cancellationReason", details);
        }
        return payload;
    }

    private QueueSession findAuthorizedSessionForUpdate(
            UUID sessionId,
            UUID actingUserId,
            Collection<? extends GrantedAuthority> authorities
    ) {
        validateActingUser(actingUserId);
        requireId(sessionId, "session ID");

        QueueSession session = queueSessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new QueueValidationException(
                        "Queue session not found: " + sessionId,
                        QueueValidationCategory.NOT_FOUND
                ));
        Queue queue = session.getQueue();
        administratorAuthorizationService.requireQueueManagement(
                actingUserId,
                authorities,
                queue.getBusiness().getId(),
                queue.getId()
        );
        return session;
    }

    private void validateSessionSchedule(LocalDate sessionDate, Instant scheduledStartAt) {
        if (sessionDate == null) {
            throw new QueueValidationException("Session date is required");
        }
        if (scheduledStartAt == null) {
            throw new QueueValidationException("Scheduled start time is required");
        }
    }

    private ZoneId resolveBusinessZone(Queue queue) {
        try {
            return ZoneId.of(queue.getBusiness().getTimezone());
        } catch (ZoneRulesException | NullPointerException exception) {
            throw new IllegalStateException("Business timezone is invalid", exception);
        }
    }

    private void requireOpenOrPaused(QueueSession session, String action) {
        if (session.getStatus() != QueueSessionStatus.OPEN
                && session.getStatus() != QueueSessionStatus.PAUSED) {
            throw new QueueValidationException(
                    "Cannot " + action + " a session in status " + session.getStatus(),
                    QueueValidationCategory.CONFLICT
            );
        }
    }

    private void requireStatus(
            QueueSession session,
            QueueSessionStatus requiredStatus,
            String action
    ) {
        if (session.getStatus() != requiredStatus) {
            throw new QueueValidationException(
                    "Cannot " + action + " a session in status " + session.getStatus(),
                    QueueValidationCategory.CONFLICT
            );
        }
    }

    private void validateActingUser(UUID actingUserId) {
        requireId(actingUserId, "owner user ID");
    }

    private void requireId(UUID id, String fieldName) {
        if (id == null) {
            throw new QueueValidationException(fieldName + " is required");
        }
    }
}
