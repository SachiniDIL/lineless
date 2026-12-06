package com.lineless.queue_service.service;

import com.lineless.queue_service.dto.responses.MyQueueEntryResponse;
import com.lineless.queue_service.dto.responses.QueueSessionSummaryResponse;
import com.lineless.queue_service.dto.responses.SessionQueueEntryResponse;
import com.lineless.queue_service.entity.*;
import com.lineless.queue_service.enums.QueueEntryStatus;
import com.lineless.queue_service.enums.QueueOperationType;
import com.lineless.queue_service.enums.QueueSessionStatus;
import com.lineless.queue_service.exception.QueueValidationCategory;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.repository.OutboxEventRepository;
import com.lineless.queue_service.repository.QueueEntryRepository;
import com.lineless.queue_service.repository.QueueOperationRepository;
import com.lineless.queue_service.repository.QueueSessionRepository;
import com.lineless.queue_service.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class QueueEntryService {

    private static final List<QueueEntryStatus> ACTIVE_ENTRY_STATUSES = List.of(
            QueueEntryStatus.WAITING,
            QueueEntryStatus.CALLED
    );

    private final QueueEntryRepository queueEntryRepository;
    private final QueueSessionRepository queueSessionRepository;
    private final QueueOperationRepository queueOperationRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final Clock clock;
    private final AdministratorAuthorizationService administratorAuthorizationService;
    private final AuthenticatedUser authenticatedUser;

    @Transactional
    public QueueEntry joinQueue(UUID sessionId) {
        requireId(sessionId, "session ID");
        UUID customerUserId = authenticatedUser.getUserId();
        requireId(customerUserId, "customer user ID");

        QueueSession session = queueSessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new QueueValidationException(
                        "Queue session not found: " + sessionId,
                        QueueValidationCategory.NOT_FOUND
                ));

        if (session.getStatus() != QueueSessionStatus.OPEN) {
            throw new QueueValidationException(
                    "Cannot join a session in status " + session.getStatus(),
                    QueueValidationCategory.CONFLICT
            );
        }

        boolean alreadyHasActiveEntry = queueEntryRepository
                .findFirstBySessionIdAndCustomerUserIdAndStatusInOrderByTicketNumberAsc(
                        sessionId,
                        customerUserId,
                        ACTIVE_ENTRY_STATUSES
                )
                .isPresent();
        if (alreadyHasActiveEntry) {
            throw new QueueValidationException(
                    "Customer already has an active entry in this session",
                    QueueValidationCategory.CONFLICT
            );
        }

        long activeEntryCount = queueEntryRepository.countBySessionIdAndStatusIn(
                sessionId,
                ACTIVE_ENTRY_STATUSES
        );
        if (activeEntryCount >= session.getCapacity()) {
            throw new QueueValidationException(
                    "Queue session has reached its capacity",
                    QueueValidationCategory.CONFLICT
            );
        }

        int ticketNumber = session.getNextTicketNumber();
        String ticketCode = String.format(Locale.ROOT, "Q%03d", ticketNumber);

        QueueEntry entry = BeanUtils.instantiateClass(QueueEntry.class);
        entry.setSession(session);
        entry.setCustomerUserId(customerUserId);
        entry.setTicketNumber(ticketNumber);
        entry.setTicketCode(ticketCode);
        entry.setStatus(QueueEntryStatus.WAITING);
        QueueEntry savedEntry = queueEntryRepository.saveAndFlush(entry);

        session.setNextTicketNumber(ticketNumber + 1);
        queueSessionRepository.save(session);

        QueueOperation operation = BeanUtils.instantiateClass(QueueOperation.class);
        operation.setQueueEntry(savedEntry);
        operation.setOperationType(QueueOperationType.JOINED);
        operation.setPerformedByUserId(customerUserId);
        queueOperationRepository.save(operation);

        OutboxEvent outboxEvent = BeanUtils.instantiateClass(OutboxEvent.class);
        outboxEvent.setAggregateType("QueueEntry");
        outboxEvent.setAggregateId(savedEntry.getId());
        outboxEvent.setEventType("QUEUE_ENTRY_JOINED");
        outboxEvent.setPayload(createJoinedEventPayload(savedEntry));
        outboxEventRepository.save(outboxEvent);

        return savedEntry;
    }

    @Transactional
    public QueueEntry callNext(
            UUID sessionId,
            UUID actingUserId,
            Collection<? extends GrantedAuthority> authorities
    ) {
        requireId(sessionId, "session ID");
        requireId(actingUserId, "administrator user ID");

        QueueSession session = queueSessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new QueueValidationException(
                        "Queue session not found: " + sessionId,
                        QueueValidationCategory.NOT_FOUND
                ));
        requireQueueManagement(session, actingUserId, authorities);

        if (session.getStatus() != QueueSessionStatus.OPEN) {
            throw new QueueValidationException(
                    "Cannot call an entry in a session with status " + session.getStatus(),
                    QueueValidationCategory.CONFLICT
            );
        }
        if (session.getScheduledStartAt() == null) {
            throw new QueueValidationException("Session scheduled start time is required");
        }

        Instant now = clock.instant();
        if (now.isBefore(session.getScheduledStartAt())) {
            throw new QueueValidationException(
                    "Cannot call entries before the session starts",
                    QueueValidationCategory.CONFLICT
            );
        }

        boolean anotherEntryIsCalled = queueEntryRepository
                .findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                        sessionId,
                        QueueEntryStatus.CALLED
                )
                .isPresent();
        if (anotherEntryIsCalled) {
            throw new QueueValidationException(
                    "A queue entry is already being called in this session",
                    QueueValidationCategory.CONFLICT
            );
        }

        QueueEntry entry = queueEntryRepository
                .findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                        sessionId,
                        QueueEntryStatus.WAITING
                )
                .orElseThrow(() -> new QueueValidationException(
                        "No waiting queue entries remain in this session",
                        QueueValidationCategory.CONFLICT
                ));

        entry.setStatus(QueueEntryStatus.CALLED);
        entry.setCalledAt(now);
        QueueEntry savedEntry = queueEntryRepository.save(entry);

        QueueOperation operation = BeanUtils.instantiateClass(QueueOperation.class);
        operation.setQueueEntry(savedEntry);
        operation.setOperationType(QueueOperationType.CALLED);
        operation.setPerformedByUserId(actingUserId);
        queueOperationRepository.save(operation);

        OutboxEvent outboxEvent = BeanUtils.instantiateClass(OutboxEvent.class);
        outboxEvent.setAggregateType("QueueEntry");
        outboxEvent.setAggregateId(savedEntry.getId());
        outboxEvent.setEventType("QUEUE_ENTRY_CALLED");
        outboxEvent.setPayload(createEntryEventPayload(savedEntry));
        outboxEventRepository.save(outboxEvent);

        return savedEntry;
    }

    @Transactional
    public QueueEntry completeEntry(
            UUID sessionId,
            UUID entryId,
            UUID actingUserId,
            Collection<? extends GrantedAuthority> authorities
    ) {
        requireId(sessionId, "session ID");
        requireId(entryId, "entry ID");
        requireId(actingUserId, "administrator user ID");

        QueueSession session = queueSessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new QueueValidationException(
                        "Queue session not found: " + sessionId,
                        QueueValidationCategory.NOT_FOUND
                ));
        requireQueueManagement(session, actingUserId, authorities);
        if (session.getStatus() != QueueSessionStatus.OPEN) {
            throw new QueueValidationException(
                    "Cannot complete an entry in a session with status " + session.getStatus(),
                    QueueValidationCategory.CONFLICT
            );
        }

        QueueEntry entry = queueEntryRepository.findByIdAndSessionId(entryId, sessionId)
                .orElseThrow(() -> new QueueValidationException(
                        "Queue entry not found in session: " + entryId,
                        QueueValidationCategory.NOT_FOUND
                ));
        if (entry.getStatus() != QueueEntryStatus.CALLED) {
            throw new QueueValidationException(
                    "Cannot complete a queue entry in status " + entry.getStatus(),
                    QueueValidationCategory.CONFLICT
            );
        }

        entry.setStatus(QueueEntryStatus.COMPLETED);
        entry.setCompletedAt(clock.instant());
        QueueEntry savedEntry = queueEntryRepository.save(entry);

        QueueOperation operation = BeanUtils.instantiateClass(QueueOperation.class);
        operation.setQueueEntry(savedEntry);
        operation.setOperationType(QueueOperationType.COMPLETED);
        operation.setPerformedByUserId(actingUserId);
        queueOperationRepository.save(operation);

        OutboxEvent outboxEvent = BeanUtils.instantiateClass(OutboxEvent.class);
        outboxEvent.setAggregateType("QueueEntry");
        outboxEvent.setAggregateId(savedEntry.getId());
        outboxEvent.setEventType("QUEUE_ENTRY_COMPLETED");
        outboxEvent.setPayload(createEntryEventPayload(savedEntry));
        outboxEventRepository.save(outboxEvent);

        return savedEntry;
    }

    @Transactional
    public QueueEntry skipEntry(
            UUID sessionId,
            UUID entryId,
            UUID actingUserId,
            Collection<? extends GrantedAuthority> authorities
    ) {
        requireId(sessionId, "session ID");
        requireId(entryId, "entry ID");
        requireId(actingUserId, "administrator user ID");

        QueueSession session = queueSessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new QueueValidationException(
                        "Queue session not found: " + sessionId,
                        QueueValidationCategory.NOT_FOUND
                ));
        requireQueueManagement(session, actingUserId, authorities);
        if (session.getStatus() != QueueSessionStatus.OPEN) {
            throw new QueueValidationException(
                    "Cannot skip an entry in a session with status " + session.getStatus(),
                    QueueValidationCategory.CONFLICT
            );
        }

        QueueEntry entry = queueEntryRepository.findByIdAndSessionId(entryId, sessionId)
                .orElseThrow(() -> new QueueValidationException(
                        "Queue entry not found in session: " + entryId,
                        QueueValidationCategory.NOT_FOUND
                ));
        if (entry.getStatus() != QueueEntryStatus.CALLED) {
            throw new QueueValidationException(
                    "Cannot skip a queue entry in status " + entry.getStatus(),
                    QueueValidationCategory.CONFLICT
            );
        }

        entry.setStatus(QueueEntryStatus.SKIPPED);
        QueueEntry savedEntry = queueEntryRepository.save(entry);

        QueueOperation operation = BeanUtils.instantiateClass(QueueOperation.class);
        operation.setQueueEntry(savedEntry);
        operation.setOperationType(QueueOperationType.SKIPPED);
        operation.setPerformedByUserId(actingUserId);
        queueOperationRepository.save(operation);

        OutboxEvent outboxEvent = BeanUtils.instantiateClass(OutboxEvent.class);
        outboxEvent.setAggregateType("QueueEntry");
        outboxEvent.setAggregateId(savedEntry.getId());
        outboxEvent.setEventType("QUEUE_ENTRY_SKIPPED");
        outboxEvent.setPayload(createEntryEventPayload(savedEntry));
        outboxEventRepository.save(outboxEvent);

        return savedEntry;
    }

    @Transactional
    public QueueEntry leaveQueue(UUID sessionId, UUID entryId) {
        requireId(sessionId, "session ID");
        requireId(entryId, "entry ID");
        UUID customerUserId = authenticatedUser.getUserId();
        requireId(customerUserId, "customer user ID");

        QueueSession session = queueSessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new QueueValidationException(
                        "Queue session not found: " + sessionId,
                        QueueValidationCategory.NOT_FOUND
                ));
        if (session.getStatus() != QueueSessionStatus.OPEN) {
            throw new QueueValidationException(
                    "Cannot leave an entry in a session with status " + session.getStatus(),
                    QueueValidationCategory.CONFLICT
            );
        }

        QueueEntry entry = queueEntryRepository.findByIdAndSessionId(entryId, sessionId)
                .orElseThrow(() -> new QueueValidationException(
                        "Queue entry not found in session: " + entryId,
                        QueueValidationCategory.NOT_FOUND
                ));
        if (!customerUserId.equals(entry.getCustomerUserId())) {
            throw new QueueValidationException(
                    "Queue entry does not belong to this customer",
                    QueueValidationCategory.FORBIDDEN
            );
        }
        if (entry.getStatus() != QueueEntryStatus.WAITING) {
            throw new QueueValidationException(
                    "Cannot leave a queue entry in status " + entry.getStatus(),
                    QueueValidationCategory.CONFLICT
            );
        }

        entry.setStatus(QueueEntryStatus.LEFT);
        QueueEntry savedEntry = queueEntryRepository.save(entry);

        QueueOperation operation = BeanUtils.instantiateClass(QueueOperation.class);
        operation.setQueueEntry(savedEntry);
        operation.setOperationType(QueueOperationType.LEFT);
        operation.setPerformedByUserId(customerUserId);
        queueOperationRepository.save(operation);

        OutboxEvent outboxEvent = BeanUtils.instantiateClass(OutboxEvent.class);
        outboxEvent.setAggregateType("QueueEntry");
        outboxEvent.setAggregateId(savedEntry.getId());
        outboxEvent.setEventType("QUEUE_ENTRY_LEFT");
        outboxEvent.setPayload(createEntryEventPayload(savedEntry));
        outboxEventRepository.save(outboxEvent);

        return savedEntry;
    }

    @Transactional
    public QueueEntry recallEntry(
            UUID sessionId,
            UUID entryId,
            UUID actingUserId,
            Collection<? extends GrantedAuthority> authorities
    ) {
        requireId(sessionId, "session ID");
        requireId(entryId, "entry ID");
        requireId(actingUserId, "acting user ID");

        QueueSession session = queueSessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new QueueValidationException(
                        "Queue session not found: " + sessionId,
                        QueueValidationCategory.NOT_FOUND
                ));
        requireQueueManagement(session, actingUserId, authorities);
        if (session.getStatus() != QueueSessionStatus.OPEN) {
            throw new QueueValidationException(
                    "Cannot recall an entry in a session with status " + session.getStatus(),
                    QueueValidationCategory.CONFLICT
            );
        }

        QueueEntry entry = queueEntryRepository.findByIdAndSessionId(entryId, sessionId)
                .orElseThrow(() -> new QueueValidationException(
                        "Queue entry not found in session: " + entryId,
                        QueueValidationCategory.NOT_FOUND
                ));
        if (entry.getStatus() != QueueEntryStatus.SKIPPED) {
            throw new QueueValidationException(
                    "Cannot recall a queue entry in status " + entry.getStatus(),
                    QueueValidationCategory.CONFLICT
            );
        }

        boolean anotherEntryIsCalled = queueEntryRepository
                .findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                        sessionId,
                        QueueEntryStatus.CALLED
                )
                .isPresent();
        if (anotherEntryIsCalled) {
            throw new QueueValidationException(
                    "A queue entry is already being called in this session",
                    QueueValidationCategory.CONFLICT
            );
        }

        entry.setStatus(QueueEntryStatus.CALLED);
        entry.setCalledAt(clock.instant());
        QueueEntry savedEntry = queueEntryRepository.save(entry);

        QueueOperation operation = BeanUtils.instantiateClass(QueueOperation.class);
        operation.setQueueEntry(savedEntry);
        operation.setOperationType(QueueOperationType.RECALLED);
        operation.setPerformedByUserId(actingUserId);
        queueOperationRepository.save(operation);

        OutboxEvent outboxEvent = BeanUtils.instantiateClass(OutboxEvent.class);
        outboxEvent.setAggregateType("QueueEntry");
        outboxEvent.setAggregateId(savedEntry.getId());
        outboxEvent.setEventType("QUEUE_ENTRY_RECALLED");
        outboxEvent.setPayload(createEntryEventPayload(savedEntry));
        outboxEventRepository.save(outboxEvent);

        return savedEntry;
    }

    private void requireQueueManagement(
            QueueSession session,
            UUID actingUserId,
            Collection<? extends GrantedAuthority> authorities
    ) {
        UUID businessId = session.getQueue().getBusiness().getId();
        UUID queueId = session.getQueue().getId();
        administratorAuthorizationService.requireQueueManagement(
                actingUserId,
                authorities,
                businessId,
                queueId
        );
    }

    @Transactional(readOnly = true)
    public QueueSessionSummaryResponse getSessionSummary(UUID sessionId) {
        requireId(sessionId, "session ID");

        QueueSession session = queueSessionRepository.findById(sessionId)
                .orElseThrow(() -> sessionNotFound(sessionId));
        return createSessionSummary(sessionId, session);
    }

    @Transactional(readOnly = true)
    public QueueSessionSummaryResponse getSessionSummaryVisibleToUser(
            UUID sessionId,
            UUID userId
    ) {
        requireId(sessionId, "session ID");

        QueueSession session = queueSessionRepository.findById(sessionId)
                .orElseThrow(() -> sessionNotFound(sessionId));
        Business business = session.getQueue().getBusiness();
        if (!BusinessVisibility.isVisible(business)) {
            throw sessionNotFound(sessionId);
        }

        return createSessionSummary(sessionId, session);
    }

    private QueueSessionSummaryResponse createSessionSummary(UUID sessionId, QueueSession session) {
        long activeTicketCount = queueEntryRepository.countBySessionIdAndStatusIn(
                sessionId,
                ACTIVE_ENTRY_STATUSES
        );
        int availableSpaces = (int) Math.max(0L, (long) session.getCapacity() - activeTicketCount);

        return new QueueSessionSummaryResponse(
                session.getId(),
                session.getStatus(),
                session.getSessionDate(),
                session.getScheduledStartAt(),
                session.getCapacity(),
                activeTicketCount,
                availableSpaces,
                activeTicketCount >= session.getCapacity(),
                session.getNextTicketNumber(),
                String.format(Locale.ROOT, "Q%03d", session.getNextTicketNumber())
        );
    }

    private QueueValidationException sessionNotFound(UUID sessionId) {
        return new QueueValidationException(
                "Queue session not found: " + sessionId,
                QueueValidationCategory.NOT_FOUND
        );
    }

    @Transactional(readOnly = true)
    public List<MyQueueEntryResponse> getMyQueueEntries(UUID sessionId) {
        requireId(sessionId, "session ID");
        UUID customerUserId = authenticatedUser.getUserId();
        requireId(customerUserId, "customer user ID");

        queueSessionRepository.findById(sessionId)
                .orElseThrow(() -> new QueueValidationException(
                        "Queue session not found: " + sessionId,
                        QueueValidationCategory.NOT_FOUND
                ));

        return queueEntryRepository
                .findBySessionIdAndCustomerUserIdOrderByTicketNumberAsc(sessionId, customerUserId)
                .stream()
                .map(entry -> new MyQueueEntryResponse(
                        entry.getId(),
                        entry.getTicketNumber(),
                        entry.getTicketCode(),
                        entry.getStatus(),
                        entry.getJoinedAt(),
                        entry.getCalledAt(),
                        entry.getCompletedAt()
                ))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<SessionQueueEntryResponse> getSessionEntries(UUID sessionId) {
        requireId(sessionId, "session ID");

        queueSessionRepository.findById(sessionId)
                .orElseThrow(() -> new QueueValidationException(
                        "Queue session not found: " + sessionId,
                        QueueValidationCategory.NOT_FOUND
                ));

        return queueEntryRepository.findBySessionIdOrderByTicketNumberAsc(sessionId)
                .stream()
                .map(entry -> new SessionQueueEntryResponse(
                        entry.getId(),
                        entry.getCustomerUserId(),
                        entry.getTicketNumber(),
                        entry.getTicketCode(),
                        entry.getStatus(),
                        entry.getJoinedAt(),
                        entry.getCalledAt(),
                        entry.getCompletedAt()
                ))
                .toList();
    }

    private ObjectNode createJoinedEventPayload(QueueEntry entry) {
        return createEntryEventPayload(entry);
    }

    private ObjectNode createEntryEventPayload(QueueEntry entry) {
        ObjectNode payload = JsonNodeFactory.instance.objectNode();
        payload.put("entryId", entry.getId().toString());
        payload.put("sessionId", entry.getSession().getId().toString());
        payload.put("queueId", entry.getSession().getQueue().getId().toString());
        payload.put("customerUserId", entry.getCustomerUserId().toString());
        payload.put("ticketNumber", entry.getTicketNumber());
        payload.put("ticketCode", entry.getTicketCode());
        payload.put("status", entry.getStatus().name());
        return payload;
    }

    private void requireId(UUID id, String fieldName) {
        if (id == null) {
            throw new QueueValidationException(fieldName + " is required");
        }
    }
}
