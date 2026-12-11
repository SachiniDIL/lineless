package com.lineless.queue_service.service;

import com.lineless.queue_service.dto.responses.QueueSessionDiscoveryResponse;
import com.lineless.queue_service.entity.*;
import com.lineless.queue_service.enums.QueueEntryStatus;
import com.lineless.queue_service.enums.QueueOperationType;
import com.lineless.queue_service.enums.QueueSessionStatus;
import com.lineless.queue_service.enums.SessionOperationType;
import com.lineless.queue_service.exception.QueueAccessDeniedException;
import com.lineless.queue_service.exception.QueueNotFoundException;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.beans.BeanUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class QueueSessionServiceTest {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Colombo");
    private static final LocalDate SESSION_DATE = LocalDate.now(BUSINESS_ZONE);

    @Mock
    private QueueSessionRepository queueSessionRepository;

    @Mock
    private QueueRepository queueRepository;

    @Mock
    private QueueEntryRepository queueEntryRepository;

    @Mock
    private QueueOperationRepository queueOperationRepository;

    @Mock
    private SessionOperationRepository sessionOperationRepository;

    @Mock
    private OutboxEventRepository outboxEventRepository;

    @Mock
    private BusinessAdminAssignmentRepository businessAdminAssignmentRepository;

    @Mock
    private QueueAdminAssignmentRepository queueAdminAssignmentRepository;

    private QueueSessionService queueSessionService;

    @BeforeEach
    void setUp() {
        queueSessionService = new QueueSessionService(
                queueSessionRepository,
                queueRepository,
                queueEntryRepository,
                queueOperationRepository,
                sessionOperationRepository,
                outboxEventRepository,
                new AdministratorAuthorizationService(
                        businessAdminAssignmentRepository,
                        queueAdminAssignmentRepository
                )
        );
        lenient().when(businessAdminAssignmentRepository.existsActiveAssignment(any(), any()))
                .thenReturn(true);
        lenient().when(queueAdminAssignmentRepository.existsActiveAssignment(any(), any(), any()))
                .thenReturn(true);
        lenient().when(queueSessionRepository.save(any(QueueSession.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(queueSessionRepository.saveAndFlush(any(QueueSession.class)))
                .thenAnswer(invocation -> {
                    QueueSession session = invocation.getArgument(0);
                    if (session.getId() == null) {
                        session.setId(UUID.randomUUID());
                    }
                    return session;
                });
    }

    @Test
    void shouldOpenSessionWithQueueCapacityAndAudit() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        when(queueRepository.findByIdForUpdate(queue.getId()))
                .thenReturn(Optional.of(queue));
        when(queueSessionRepository.findByQueueIdAndScheduledStartAt(
                queue.getId(), SESSION_DATE.atTime(9, 0).atZone(BUSINESS_ZONE).toInstant()
        )).thenReturn(Optional.empty());

        QueueSession opened = openAsBusinessAdmin(
                queue.getId(),
                ownerId,
                SESSION_DATE,
                SESSION_DATE.atTime(9, 0).atZone(BUSINESS_ZONE).toInstant()
        );

        assertThat(opened.getStatus()).isEqualTo(QueueSessionStatus.OPEN);
        assertThat(opened.getCapacity()).isEqualTo(queue.getMaxCapacity());
        assertThat(opened.getSessionDate()).isEqualTo(SESSION_DATE);
        assertThat(opened.getScheduledStartAt())
                .isEqualTo(SESSION_DATE.atTime(9, 0).atZone(BUSINESS_ZONE).toInstant());
        assertThat(opened.getOpenedAt()).isNotNull();
        verify(sessionOperationRepository).save(any(SessionOperation.class));
        verify(outboxEventRepository).save(any(OutboxEvent.class));
    }

    @Test
    void shouldRejectDuplicateScheduledStartTimeWithoutDuplicateAuditOrEvent() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        queue.setActive(false);
        QueueSession existing = createSession(queue, QueueSessionStatus.OPEN);
        when(queueRepository.findByIdForUpdate(queue.getId()))
                .thenReturn(Optional.of(queue));
        Instant scheduledStartAt = SESSION_DATE.atStartOfDay(BUSINESS_ZONE).toInstant();
        when(queueSessionRepository.findByQueueIdAndScheduledStartAt(
                queue.getId(), scheduledStartAt
        )).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> openAsBusinessAdmin(
                queue.getId(), ownerId, SESSION_DATE, scheduledStartAt
        )).isInstanceOf(QueueValidationException.class).hasMessageContaining("scheduled start time");
        verifyNoInteractions(sessionOperationRepository, outboxEventRepository);
    }

    @Test
    void shouldRejectOpeningForInactiveQueue() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        queue.setActive(false);
        when(queueRepository.findByIdForUpdate(queue.getId()))
                .thenReturn(Optional.of(queue));

        assertThatThrownBy(() -> openAsBusinessAdmin(
                queue.getId(), ownerId, SESSION_DATE,
                SESSION_DATE.atStartOfDay(BUSINESS_ZONE).toInstant()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("inactive queue");

        verify(queueSessionRepository, never()).saveAndFlush(any(QueueSession.class));
    }

    @Test
    void shouldRejectOpeningWhenAnotherSessionExistsForQueueDate() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        QueueSession paused = createSession(queue, QueueSessionStatus.PAUSED);
        when(queueRepository.findByIdForUpdate(queue.getId()))
                .thenReturn(Optional.of(queue));
        when(queueSessionRepository.findByQueueIdAndScheduledStartAt(
                queue.getId(), SESSION_DATE.atStartOfDay(BUSINESS_ZONE).toInstant()
        )).thenReturn(Optional.of(paused));

        assertThatThrownBy(() -> openAsBusinessAdmin(
                queue.getId(), ownerId, SESSION_DATE,
                SESSION_DATE.atStartOfDay(BUSINESS_ZONE).toInstant()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("already exists");

        verify(queueSessionRepository, never()).saveAndFlush(any(QueueSession.class));
    }

    @Test
    void shouldCreateDistinctSessionsAtDifferentTimesOnSameDate() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        when(queueRepository.findByIdForUpdate(queue.getId())).thenReturn(Optional.of(queue));
        when(queueSessionRepository.findByQueueIdAndScheduledStartAt(any(), any()))
                .thenReturn(Optional.empty());

        QueueSession morning = openAsBusinessAdmin(queue.getId(), ownerId, SESSION_DATE,
                SESSION_DATE.atTime(10, 0).atZone(BUSINESS_ZONE).toInstant());
        QueueSession evening = openAsBusinessAdmin(queue.getId(), ownerId, SESSION_DATE,
                SESSION_DATE.atTime(18, 0).atZone(BUSINESS_ZONE).toInstant());

        assertThat(morning.getId()).isNotEqualTo(evening.getId());
        assertThat(morning.getSessionDate()).isEqualTo(evening.getSessionDate());
        assertThat(evening.getScheduledStartAt()).isAfter(morning.getScheduledStartAt());
        verify(queueSessionRepository, times(2)).saveAndFlush(any(QueueSession.class));
    }

    @Test
    void shouldAllowOverlappingSessionsOnSameDate() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        when(queueRepository.findByIdForUpdate(queue.getId())).thenReturn(Optional.of(queue));
        when(queueSessionRepository.findByQueueIdAndScheduledStartAt(any(), any()))
                .thenReturn(Optional.empty());

        QueueSession first = openAsBusinessAdmin(queue.getId(), ownerId, SESSION_DATE,
                SESSION_DATE.atTime(10, 0).atZone(BUSINESS_ZONE).toInstant());
        QueueSession overlapping = openAsBusinessAdmin(queue.getId(), ownerId, SESSION_DATE,
                SESSION_DATE.atTime(10, 30).atZone(BUSINESS_ZONE).toInstant());

        assertThat(overlapping.getId()).isNotEqualTo(first.getId());
    }

    @Test
    void shouldAllowDifferentStartAfterEarlierSessionClosedOrCancelled() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        when(queueRepository.findByIdForUpdate(queue.getId())).thenReturn(Optional.of(queue));
        when(queueSessionRepository.findByQueueIdAndScheduledStartAt(any(), any()))
                .thenReturn(Optional.empty());

        QueueSession closedSession = openAsBusinessAdmin(queue.getId(), ownerId, SESSION_DATE,
                SESSION_DATE.atTime(10, 0).atZone(BUSINESS_ZONE).toInstant());
        closedSession.setStatus(QueueSessionStatus.CLOSED);
        QueueSession laterSession = openAsBusinessAdmin(queue.getId(), ownerId, SESSION_DATE,
                SESSION_DATE.atTime(18, 0).atZone(BUSINESS_ZONE).toInstant());
        QueueSession cancelledSession = openAsBusinessAdmin(queue.getId(), ownerId, SESSION_DATE,
                SESSION_DATE.atTime(20, 0).atZone(BUSINESS_ZONE).toInstant());
        cancelledSession.setStatus(QueueSessionStatus.CANCELLED);

        assertThat(laterSession.getId()).isNotEqualTo(closedSession.getId());
        assertThat(cancelledSession.getId()).isNotEqualTo(laterSession.getId());
    }

    @Test
    void shouldRejectScheduledStartOnDifferentBusinessDate() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        when(queueRepository.findByIdForUpdate(queue.getId()))
                .thenReturn(Optional.of(queue));

        assertThatThrownBy(() -> openAsBusinessAdmin(
                queue.getId(), ownerId, SESSION_DATE,
                SESSION_DATE.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("business date");
    }

    @Test
    void shouldRejectOpeningForPastBusinessDate() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        LocalDate pastDate = SESSION_DATE.minusDays(1);
        when(queueRepository.findByIdForUpdate(queue.getId()))
                .thenReturn(Optional.of(queue));
        when(queueSessionRepository.findByQueueIdAndScheduledStartAt(
                queue.getId(), pastDate.atTime(9, 0).atZone(BUSINESS_ZONE).toInstant()))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> openAsBusinessAdmin(
                queue.getId(),
                ownerId,
                pastDate,
                pastDate.atTime(9, 0).atZone(BUSINESS_ZONE).toInstant()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("past business date");

        verify(queueSessionRepository, never()).saveAndFlush(any(QueueSession.class));
    }

    @Test
    void shouldOpenSessionForFutureBusinessDate() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        LocalDate futureDate = SESSION_DATE.plusDays(1);
        when(queueRepository.findByIdForUpdate(queue.getId()))
                .thenReturn(Optional.of(queue));
        when(queueSessionRepository.findByQueueIdAndScheduledStartAt(
                queue.getId(), futureDate.atTime(9, 0).atZone(BUSINESS_ZONE).toInstant()))
                .thenReturn(Optional.empty());

        QueueSession opened = openAsBusinessAdmin(
                queue.getId(),
                ownerId,
                futureDate,
                futureDate.atTime(9, 0).atZone(BUSINESS_ZONE).toInstant()
        );

        assertThat(opened.getSessionDate()).isEqualTo(futureDate);
        assertThat(opened.getStatus()).isEqualTo(QueueSessionStatus.OPEN);
    }

    @Test
    void shouldPauseAndResumeSession() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        QueueSession session = createSession(queue, QueueSessionStatus.OPEN);
        List<QueueEntry> activeEntries = List.of(
                createEntry(QueueEntryStatus.WAITING, 3),
                createEntry(QueueEntryStatus.CALLED, 7)
        );
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));

        QueueSession paused = pauseAsBusinessAdmin(session.getId(), ownerId);
        assertThat(paused.getStatus()).isEqualTo(QueueSessionStatus.PAUSED);

        QueueSession resumed = resumeAsBusinessAdmin(session.getId(), ownerId);
        assertThat(resumed.getStatus()).isEqualTo(QueueSessionStatus.OPEN);
        assertThat(resumeAsBusinessAdmin(session.getId(), ownerId))
                .isSameAs(resumed);
        assertThat(activeEntries)
                .extracting(QueueEntry::getStatus)
                .containsExactly(QueueEntryStatus.WAITING, QueueEntryStatus.CALLED);
        assertThat(activeEntries)
                .extracting(QueueEntry::getTicketNumber)
                .containsExactly(3, 7);
        verify(sessionOperationRepository).save(
                org.mockito.ArgumentMatchers.argThat(operation ->
                        operation.getOperationType() == SessionOperationType.PAUSED)
        );
        verify(sessionOperationRepository).save(
                org.mockito.ArgumentMatchers.argThat(operation ->
                        operation.getOperationType() == SessionOperationType.RESUMED)
        );
        verify(outboxEventRepository, org.mockito.Mockito.times(2))
                .save(any(OutboxEvent.class));
    }

    @Test
    void shouldNotCreateDuplicateAuditWhenPauseIsRepeated() {
        UUID ownerId = UUID.randomUUID();
        QueueSession session = createSession(createQueue(ownerId), QueueSessionStatus.OPEN);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));

        pauseAsBusinessAdmin(session.getId(), ownerId);
        pauseAsBusinessAdmin(session.getId(), ownerId);

        verify(sessionOperationRepository).save(any(SessionOperation.class));
        verify(sessionOperationRepository, org.mockito.Mockito.times(1))
                .save(any(SessionOperation.class));
        verify(outboxEventRepository, org.mockito.Mockito.times(1))
                .save(any(OutboxEvent.class));
    }

    @Test
    void shouldRejectInvalidPauseAndResumeTransitions() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        QueueSession closed = createSession(queue, QueueSessionStatus.CLOSED);
        when(queueSessionRepository.findByIdForUpdate(closed.getId()))
                .thenReturn(Optional.of(closed));

        assertThatThrownBy(() -> pauseAsBusinessAdmin(closed.getId(), ownerId))
                .isInstanceOf(QueueValidationException.class);
        assertThatThrownBy(() -> resumeAsBusinessAdmin(closed.getId(), ownerId))
                .isInstanceOf(QueueValidationException.class);
        verifyNoInteractions(sessionOperationRepository, outboxEventRepository);
    }

    @Test
    void shouldPreventClosingWhenActiveEntriesRemain() {
        UUID ownerId = UUID.randomUUID();
        QueueSession session = createSession(createQueue(ownerId), QueueSessionStatus.OPEN);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.countBySessionIdAndStatusIn(
                session.getId(), List.of(QueueEntryStatus.WAITING, QueueEntryStatus.CALLED)
        )).thenReturn(1L);

        assertThatThrownBy(() -> closeAsBusinessAdmin(session.getId(), ownerId))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("WAITING or CALLED");

        verifyNoInteractions(sessionOperationRepository, outboxEventRepository);
    }

    @Test
    void shouldCloseSessionWhenNoActiveEntriesRemain() {
        UUID ownerId = UUID.randomUUID();
        QueueSession session = createSession(createQueue(ownerId), QueueSessionStatus.PAUSED);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.countBySessionIdAndStatusIn(
                session.getId(), List.of(QueueEntryStatus.WAITING, QueueEntryStatus.CALLED)
        )).thenReturn(0L);

        QueueSession closed = closeAsBusinessAdmin(session.getId(), ownerId);

        assertThat(closed.getStatus()).isEqualTo(QueueSessionStatus.CLOSED);
        assertThat(closed.getClosedAt()).isNotNull();
        verify(sessionOperationRepository).save(any(SessionOperation.class));
    }

    @Test
    void shouldNotDuplicateAuditWhenCloseIsRepeated() {
        UUID ownerId = UUID.randomUUID();
        QueueSession session = createSession(createQueue(ownerId), QueueSessionStatus.OPEN);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));

        closeAsBusinessAdmin(session.getId(), ownerId);
        closeAsBusinessAdmin(session.getId(), ownerId);

        verify(queueEntryRepository).countBySessionIdAndStatusIn(
                session.getId(), List.of(QueueEntryStatus.WAITING, QueueEntryStatus.CALLED)
        );
        verify(sessionOperationRepository).save(any(SessionOperation.class));
        verify(sessionOperationRepository, org.mockito.Mockito.times(1))
                .save(any(SessionOperation.class));
    }

    @Test
    void shouldCancelSessionAndOnlyCancelWaitingAndCalledEntries() {
        UUID ownerId = UUID.randomUUID();
        QueueSession session = createSession(createQueue(ownerId), QueueSessionStatus.OPEN);
        List<QueueEntry> entries = List.of(
                createEntry(session, QueueEntryStatus.WAITING, 1),
                createEntry(session, QueueEntryStatus.WAITING, 2),
                createEntry(session, QueueEntryStatus.CALLED, 3),
                createEntry(QueueEntryStatus.COMPLETED),
                createEntry(QueueEntryStatus.SKIPPED),
                createEntry(QueueEntryStatus.LEFT),
                createEntry(QueueEntryStatus.CANCELLED)
        );
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findBySessionIdAndStatusIn(
                session.getId(), List.of(QueueEntryStatus.WAITING, QueueEntryStatus.CALLED)
        )).thenReturn(entries.subList(0, 3));

        QueueSession cancelled = cancelAsBusinessAdmin(
                session.getId(), ownerId, "  Unexpected closure  "
        );

        assertThat(cancelled.getStatus()).isEqualTo(QueueSessionStatus.CANCELLED);
        assertThat(cancelled.getCancellationReason()).isEqualTo("Unexpected closure");
        assertThat(cancelled.getClosedAt()).isNotNull();
        assertThat(entries)
                .extracting(QueueEntry::getStatus)
                .containsExactly(
                        QueueEntryStatus.CANCELLED,
                        QueueEntryStatus.CANCELLED,
                        QueueEntryStatus.CANCELLED,
                        QueueEntryStatus.COMPLETED,
                        QueueEntryStatus.SKIPPED,
                        QueueEntryStatus.LEFT,
                        QueueEntryStatus.CANCELLED
                );
        verify(queueEntryRepository).saveAll(entries.subList(0, 3));
        verify(queueOperationRepository).saveAll(
                org.mockito.ArgumentMatchers.argThat(savedOperations -> {
                    List<QueueOperation> operations = java.util.stream.StreamSupport
                            .stream(savedOperations.spliterator(), false)
                            .toList();
                    assertThat(operations).hasSize(3);
                    assertThat(operations)
                            .extracting(operation -> operation.getQueueEntry().getId())
                            .containsExactlyInAnyOrder(
                                    entries.get(0).getId(),
                                    entries.get(1).getId(),
                                    entries.get(2).getId()
                            );
                    assertThat(operations)
                            .extracting(QueueOperation::getOperationType)
                            .containsOnly(QueueOperationType.CANCELLED);
                    assertThat(operations)
                            .extracting(QueueOperation::getPerformedByUserId)
                            .containsOnly(ownerId);
                    assertThat(operations)
                            .allSatisfy(operation -> assertThat(
                                    operation.getDetails()
                                            .get("cancellationReason")
                                            .asString()
                            )
                                    .isEqualTo("Unexpected closure"));
                    return true;
                })
        );
        verify(sessionOperationRepository).save(any(SessionOperation.class));
        verify(outboxEventRepository).saveAll(
                org.mockito.ArgumentMatchers.argThat(savedEvents -> {
                    List<OutboxEvent> events = java.util.stream.StreamSupport
                            .stream(savedEvents.spliterator(), false)
                            .toList();
                    assertThat(events).hasSize(3);
                    assertThat(events)
                            .extracting(OutboxEvent::getEventType)
                            .containsOnly("QUEUE_ENTRY_CANCELLED");
                    assertThat(events)
                            .extracting(OutboxEvent::getAggregateType)
                            .containsOnly("QueueEntry");
                    assertThat(events)
                            .extracting(OutboxEvent::getAggregateId)
                            .containsExactlyInAnyOrder(
                                    entries.get(0).getId(),
                                    entries.get(1).getId(),
                                    entries.get(2).getId()
                            );
                    assertThat(events).allSatisfy(event -> {
                        assertThat(event.getPayload().get("sessionId").asString())
                                .isEqualTo(session.getId().toString());
                        assertThat(event.getPayload().get("queueId").asString())
                                .isEqualTo(session.getQueue().getId().toString());
                        assertThat(event.getPayload().get("status").asString())
                                .isEqualTo(QueueEntryStatus.CANCELLED.name());
                        assertThat(event.getPayload().get("cancellationReason").asString())
                                .isEqualTo("Unexpected closure");
                    });
                    for (int index = 0; index < 3; index++) {
                        QueueEntry entry = entries.get(index);
                        OutboxEvent event = events.stream()
                                .filter(candidate -> candidate.getAggregateId().equals(entry.getId()))
                                .findFirst()
                                .orElseThrow();
                        assertThat(event.getPayload().get("entryId").asString())
                                .isEqualTo(entry.getId().toString());
                        assertThat(event.getPayload().get("customerUserId").asString())
                                .isEqualTo(entry.getCustomerUserId().toString());
                        assertThat(event.getPayload().get("ticketNumber").asInt())
                                .isEqualTo(entry.getTicketNumber());
                        assertThat(event.getPayload().get("ticketCode").asString())
                                .isEqualTo(entry.getTicketCode());
                    }
                    return true;
                })
        );
        ArgumentCaptor<OutboxEvent> sessionEventCaptor =
                ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventRepository).save(sessionEventCaptor.capture());
        OutboxEvent sessionEvent = sessionEventCaptor.getValue();
        assertThat(sessionEvent.getEventType()).isEqualTo("QUEUE_SESSION_CANCELLED");
        assertThat(sessionEvent.getAggregateType()).isEqualTo("QueueSession");
        assertThat(sessionEvent.getAggregateId()).isEqualTo(session.getId());
        assertThat(sessionEvent.getPayload().get("cancellationReason").asString())
                .isEqualTo("Unexpected closure");
    }

    @Test
    void shouldAllowCancellationAfterScheduledStart() {
        UUID ownerId = UUID.randomUUID();
        QueueSession session = createSession(createQueue(ownerId), QueueSessionStatus.PAUSED);
        session.setScheduledStartAt(Instant.parse("2020-01-01T00:00:00Z"));
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findBySessionIdAndStatusIn(
                session.getId(), List.of(QueueEntryStatus.WAITING, QueueEntryStatus.CALLED)
        )).thenReturn(List.of());

        assertThat(cancelAsBusinessAdmin(
                session.getId(), ownerId, "Cancelled after start"
        ).getStatus()).isEqualTo(QueueSessionStatus.CANCELLED);
    }

    @Test
    void shouldNotDuplicateAuditWhenCancellationIsRepeated() {
        UUID ownerId = UUID.randomUUID();
        QueueSession session = createSession(createQueue(ownerId), QueueSessionStatus.OPEN);
        List<QueueEntry> activeEntries = List.of(
                createEntry(session, QueueEntryStatus.WAITING, 1),
                createEntry(session, QueueEntryStatus.CALLED, 2)
        );
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findBySessionIdAndStatusIn(
                session.getId(), List.of(QueueEntryStatus.WAITING, QueueEntryStatus.CALLED)
        )).thenReturn(activeEntries);

        cancelAsBusinessAdmin(session.getId(), ownerId, "Reason");
        cancelAsBusinessAdmin(session.getId(), ownerId, "Different reason");

        verify(sessionOperationRepository).save(any(SessionOperation.class));
        verify(sessionOperationRepository, org.mockito.Mockito.times(1))
                .save(any(SessionOperation.class));
        verify(outboxEventRepository, org.mockito.Mockito.times(1))
                .saveAll(any());
        verify(outboxEventRepository, org.mockito.Mockito.times(1))
                .save(any(OutboxEvent.class));
        verify(queueOperationRepository, org.mockito.Mockito.times(1))
                .saveAll(any());
    }

    @Test
    void shouldRejectManagementByAnotherBusinessOwner() {
        UUID creatorId = UUID.randomUUID();
        UUID unauthorizedUserId = UUID.randomUUID();
        Queue queue = createQueue(creatorId);
        QueueSession session = createSession(queue, QueueSessionStatus.OPEN);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                unauthorizedUserId,
                queue.getBusiness().getId(),
                queue.getId()
        )).thenReturn(false);
        when(businessAdminAssignmentRepository.existsActiveAssignment(
                unauthorizedUserId,
                queue.getBusiness().getId()
        )).thenReturn(false);

        assertThatThrownBy(() -> queueSessionService.pauseSession(
                session.getId(),
                unauthorizedUserId,
                authorities("ROLE_BUSINESS_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);

        verifyNoInteractions(sessionOperationRepository, outboxEventRepository);
    }

    @Test
    void shouldAllowAssignedBusinessAdminToOpenAndManageAnotherCreatorsQueueSession() {
        UUID creatorId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        Queue queue = createQueue(creatorId);
        when(queueRepository.findByIdForUpdate(queue.getId())).thenReturn(Optional.of(queue));
        when(queueSessionRepository.findByQueueIdAndScheduledStartAt(
                queue.getId(), SESSION_DATE.atTime(9, 0).atZone(BUSINESS_ZONE).toInstant()))
                .thenReturn(Optional.empty());

        QueueSession opened = queueSessionService.openSession(
                queue.getId(),
                adminId,
                authorities("ROLE_BUSINESS_ADMIN"),
                SESSION_DATE,
                SESSION_DATE.atTime(9, 0).atZone(BUSINESS_ZONE).toInstant()
        );
        when(queueSessionRepository.findByIdForUpdate(opened.getId()))
                .thenReturn(Optional.of(opened));

        assertThat(queueSessionService.pauseSession(
                opened.getId(),
                adminId,
                authorities("ROLE_BUSINESS_ADMIN")
        ).getStatus()).isEqualTo(QueueSessionStatus.PAUSED);
        verify(businessAdminAssignmentRepository, times(2)).existsActiveAssignment(
                adminId,
                queue.getBusiness().getId()
        );
    }

    @Test
    void shouldAllowAssignedQueueAdminToOpenAndManageTheirAssignedQueue() {
        UUID creatorId = UUID.randomUUID();
        UUID queueAdminId = UUID.randomUUID();
        Queue queue = createQueue(creatorId);
        when(businessAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId, queue.getBusiness().getId()
        )).thenReturn(false);
        when(queueRepository.findByIdForUpdate(queue.getId())).thenReturn(Optional.of(queue));
        when(queueSessionRepository.findByQueueIdAndScheduledStartAt(
                queue.getId(), SESSION_DATE.atTime(9, 0).atZone(BUSINESS_ZONE).toInstant()))
                .thenReturn(Optional.empty());

        QueueSession opened = queueSessionService.openSession(
                queue.getId(),
                queueAdminId,
                authorities("ROLE_QUEUE_ADMIN"),
                SESSION_DATE,
                SESSION_DATE.atTime(9, 0).atZone(BUSINESS_ZONE).toInstant()
        );
        when(queueSessionRepository.findByIdForUpdate(opened.getId()))
                .thenReturn(Optional.of(opened));

        assertThat(queueSessionService.pauseSession(
                opened.getId(),
                queueAdminId,
                authorities("ROLE_QUEUE_ADMIN")
        ).getStatus()).isEqualTo(QueueSessionStatus.PAUSED);
        verify(queueAdminAssignmentRepository, times(2)).existsActiveAssignment(
                queueAdminId,
                queue.getBusiness().getId(),
                queue.getId()
        );
    }

    @Test
    void shouldDenyQueueAdminForQueueAssignedToAnotherAdministrator() {
        UUID queueAdminId = UUID.randomUUID();
        Queue queue = createQueue(UUID.randomUUID());
        QueueSession session = createSession(queue, QueueSessionStatus.OPEN);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(businessAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId, queue.getBusiness().getId()
        )).thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId,
                queue.getBusiness().getId(),
                queue.getId()
        )).thenReturn(false);

        assertThatThrownBy(() -> queueSessionService.pauseSession(
                session.getId(), queueAdminId, authorities("ROLE_QUEUE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);
        verifyNoInteractions(sessionOperationRepository, outboxEventRepository);
    }

    @Test
    void shouldDenyQueueAdminForQueueInAnotherBusiness() {
        UUID queueAdminId = UUID.randomUUID();
        Queue assignedQueueInOtherBusiness = createQueue(UUID.randomUUID());
        Queue queue = createQueue(UUID.randomUUID());
        assertThat(assignedQueueInOtherBusiness.getBusiness().getId())
                .isNotEqualTo(queue.getBusiness().getId());
        QueueSession session = createSession(queue, QueueSessionStatus.OPEN);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(businessAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId, queue.getBusiness().getId()
        )).thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId,
                queue.getBusiness().getId(),
                queue.getId()
        )).thenReturn(false);

        assertThatThrownBy(() -> queueSessionService.pauseSession(
                session.getId(), queueAdminId, authorities("ROLE_QUEUE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);
        verify(queueAdminAssignmentRepository).existsActiveAssignment(
                queueAdminId,
                queue.getBusiness().getId(),
                queue.getId()
        );
    }

    @Test
    void shouldDenyQueueAdminWhenParentBusinessAssignmentIsRevoked() {
        UUID queueAdminId = UUID.randomUUID();
        Queue queue = createQueue(UUID.randomUUID());
        QueueSession session = createSession(queue, QueueSessionStatus.OPEN);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(businessAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId, queue.getBusiness().getId()
        )).thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId,
                queue.getBusiness().getId(),
                queue.getId()
        )).thenReturn(false);

        assertThatThrownBy(() -> queueSessionService.resumeSession(
                session.getId(), queueAdminId, authorities("ROLE_QUEUE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);
        verifyNoInteractions(sessionOperationRepository, outboxEventRepository);
    }

    @Test
    void shouldDenyQueueAdminWhenChildQueueAssignmentIsRevoked() {
        UUID queueAdminId = UUID.randomUUID();
        Queue queue = createQueue(UUID.randomUUID());
        QueueSession session = createSession(queue, QueueSessionStatus.OPEN);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(businessAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId, queue.getBusiness().getId()
        )).thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId,
                queue.getBusiness().getId(),
                queue.getId()
        )).thenReturn(false);

        assertThatThrownBy(() -> queueSessionService.closeSession(
                session.getId(), queueAdminId, authorities("ROLE_QUEUE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);
        verifyNoInteractions(queueEntryRepository, sessionOperationRepository, outboxEventRepository);
    }

    @Test
    void shouldDenyBusinessCreatorWithoutAdministratorAssignment() {
        UUID creatorId = UUID.randomUUID();
        Queue queue = createQueue(creatorId);
        QueueSession session = createSession(queue, QueueSessionStatus.OPEN);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                creatorId,
                queue.getBusiness().getId(),
                queue.getId()
        )).thenReturn(false);
        when(businessAdminAssignmentRepository.existsActiveAssignment(
                creatorId,
                queue.getBusiness().getId()
        )).thenReturn(false);

        assertThatThrownBy(() -> queueSessionService.cancelSession(
                session.getId(),
                creatorId,
                authorities("ROLE_BUSINESS_ADMIN"),
                "Cancellation"
        )).isInstanceOf(QueueAccessDeniedException.class);
        verifyNoInteractions(queueEntryRepository, queueOperationRepository,
                sessionOperationRepository, outboxEventRepository);
    }

    @Test
    void shouldDenyPlatformAdminWithoutBusinessOrQueueAdminAssignment() {
        UUID platformAdminId = UUID.randomUUID();
        Queue queue = createQueue(UUID.randomUUID());
        QueueSession session = createSession(queue, QueueSessionStatus.OPEN);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(businessAdminAssignmentRepository.existsActiveAssignment(
                platformAdminId, queue.getBusiness().getId()
        )).thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                platformAdminId, queue.getBusiness().getId(), queue.getId()
        )).thenReturn(false);

        assertThatThrownBy(() -> queueSessionService.pauseSession(
                session.getId(), platformAdminId, authorities("ROLE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);
        verify(businessAdminAssignmentRepository).existsActiveAssignment(
                platformAdminId, queue.getBusiness().getId()
        );
        verify(queueAdminAssignmentRepository).existsActiveAssignment(
                platformAdminId, queue.getBusiness().getId(), queue.getId()
        );
        verifyNoInteractions(sessionOperationRepository, outboxEventRepository);
    }

    @Test
    void shouldUseBusinessAdminAccessForDualRoleUserWithActiveBusinessAssignment() {
        UUID adminId = UUID.randomUUID();
        Queue queue = createQueue(UUID.randomUUID());
        QueueSession session = createSession(queue, QueueSessionStatus.OPEN);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(businessAdminAssignmentRepository.existsActiveAssignment(
                adminId,
                queue.getBusiness().getId()
        )).thenReturn(true);

        assertThat(queueSessionService.pauseSession(
                session.getId(),
                adminId,
                authorities("ROLE_BUSINESS_ADMIN", "ROLE_QUEUE_ADMIN")
        ).getStatus()).isEqualTo(QueueSessionStatus.PAUSED);
        verifyNoInteractions(queueAdminAssignmentRepository);
    }

    @Test
    void shouldDiscoverPublicQueueSessionsForAnonymousUsersWithGroupedOccupancy() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        List<QueueSession> sessions = List.of(
                createSession(queue, QueueSessionStatus.OPEN),
                createSession(queue, QueueSessionStatus.PAUSED),
                createSession(queue, QueueSessionStatus.CLOSED),
                createSession(queue, QueueSessionStatus.CANCELLED)
        );
        sessions.get(0).setCapacity(10);
        sessions.get(1).setCapacity(5);
        when(queueRepository.findById(queue.getId())).thenReturn(Optional.of(queue));
        when(queueSessionRepository.findByQueueIdOrderBySessionDateAsc(queue.getId()))
                .thenReturn(sessions);
        List<QueueEntryRepository.SessionOccupiedPlaces> groupedCounts = List.of(
                occupiedPlaces(sessions.get(0).getId(), 3L),
                occupiedPlaces(sessions.get(1).getId(), 5L)
        );
        when(queueEntryRepository.findOccupiedPlacesBySessionIdsAndStatusIn(
                sessions.stream().map(QueueSession::getId).toList(),
                List.of(QueueEntryStatus.WAITING, QueueEntryStatus.CALLED)
        )).thenReturn(groupedCounts);

        List<QueueSessionDiscoveryResponse> result = queueSessionService
                .getSessionsVisibleToUser(queue.getId(), null, null);

        assertThat(result).extracting(QueueSessionDiscoveryResponse::status)
                .containsExactly(QueueSessionStatus.OPEN, QueueSessionStatus.PAUSED,
                        QueueSessionStatus.CLOSED, QueueSessionStatus.CANCELLED);
        assertThat(result).extracting(QueueSessionDiscoveryResponse::occupiedPlaces)
                .containsExactly(3L, 5L, 0L, 0L);
        assertThat(result).extracting(QueueSessionDiscoveryResponse::availablePlaces)
                .containsExactly(7, 0, 50, 50);
        assertThat(result.getFirst().queueId()).isEqualTo(queue.getId());
        verify(queueEntryRepository).findOccupiedPlacesBySessionIdsAndStatusIn(
                sessions.stream().map(QueueSession::getId).toList(),
                List.of(QueueEntryStatus.WAITING, QueueEntryStatus.CALLED)
        );
        verify(queueEntryRepository, org.mockito.Mockito.times(1))
                .findOccupiedPlacesBySessionIdsAndStatusIn(any(), any());
        verify(queueEntryRepository, never()).countBySessionIdAndStatusIn(any(), any());
    }

    @Test
    void shouldAllowAuthenticatedUserToDiscoverPublicQueueSessionsAndFilterDates() {
        UUID ownerId = UUID.randomUUID();
        Queue queue = createQueue(ownerId);
        LocalDate fromDate = SESSION_DATE.plusDays(1);
        LocalDate toDate = SESSION_DATE.plusDays(3);
        QueueSession session = createSession(queue, QueueSessionStatus.OPEN);
        when(queueRepository.findById(queue.getId())).thenReturn(Optional.of(queue));
        when(queueSessionRepository.findByQueueIdAndSessionDateBetweenOrderBySessionDateAsc(
                queue.getId(), fromDate, toDate
        )).thenReturn(List.of(session));
        when(queueEntryRepository.findOccupiedPlacesBySessionIdsAndStatusIn(any(), any()))
                .thenReturn(List.of());

        List<QueueSessionDiscoveryResponse> result = queueSessionService
                .getSessionsVisibleToUser(queue.getId(), fromDate, toDate);

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().occupiedPlaces()).isZero();
        assertThat(result.getFirst().availablePlaces()).isEqualTo(session.getCapacity());
        verify(queueSessionRepository).findByQueueIdAndSessionDateBetweenOrderBySessionDateAsc(
                queue.getId(), fromDate, toDate
        );
    }

    @Test
    void shouldDiscoverSessionsForBusinessWithFalsePublicFlagAndHideInactiveQueues() {
        UUID ownerId = UUID.randomUUID();
        Queue privateQueue = createQueue(ownerId);
        privateQueue.getBusiness().setPublic(false);
        QueueSession publicSession = createSession(privateQueue, QueueSessionStatus.OPEN);
        when(queueRepository.findById(privateQueue.getId())).thenReturn(Optional.of(privateQueue));
        when(queueSessionRepository.findByQueueIdOrderBySessionDateAsc(privateQueue.getId()))
                .thenReturn(List.of(publicSession));
        when(queueEntryRepository.findOccupiedPlacesBySessionIdsAndStatusIn(any(), any()))
                .thenReturn(List.of());

        assertThat(queueSessionService.getSessionsVisibleToUser(
                privateQueue.getId(), null, null
        )).extracting(QueueSessionDiscoveryResponse::sessionId)
                .containsExactly(publicSession.getId());

        Queue inactiveQueue = createQueue(ownerId);
        inactiveQueue.setActive(false);
        when(queueRepository.findById(inactiveQueue.getId())).thenReturn(Optional.of(inactiveQueue));
        assertThatThrownBy(() -> queueSessionService.getSessionsVisibleToUser(
                inactiveQueue.getId(), null, null
        )).isInstanceOf(QueueNotFoundException.class);
        verify(queueSessionRepository).findByQueueIdOrderBySessionDateAsc(privateQueue.getId());
        verify(queueSessionRepository, never()).findByQueueIdOrderBySessionDateAsc(inactiveQueue.getId());
    }

    @Test
    void shouldReturnEmptyForQueueWithoutSessionsAndRejectInvalidDateRange() {
        Queue queue = createQueue(UUID.randomUUID());
        when(queueRepository.findById(queue.getId())).thenReturn(Optional.of(queue));
        when(queueSessionRepository.findByQueueIdOrderBySessionDateAsc(queue.getId()))
                .thenReturn(List.of());

        assertThat(queueSessionService.getSessionsVisibleToUser(
                queue.getId(), null, null
        )).isEmpty();
        verifyNoInteractions(queueEntryRepository);
        assertThatThrownBy(() -> queueSessionService.getSessionsVisibleToUser(
                queue.getId(), SESSION_DATE.plusDays(2), SESSION_DATE.plusDays(1)
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("on or before");
    }

    @Test
    void shouldReturnNotFoundWhenQueueDoesNotExist() {
        UUID queueId = UUID.randomUUID();
        when(queueRepository.findById(queueId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> queueSessionService.getSessionsVisibleToUser(
                queueId, null, null
        )).isInstanceOf(QueueNotFoundException.class);
    }

    private QueueSession openAsBusinessAdmin(
            UUID queueId,
            UUID userId,
            LocalDate sessionDate,
            Instant scheduledStartAt
    ) {
        return queueSessionService.openSession(
                queueId,
                userId,
                authorities("ROLE_BUSINESS_ADMIN"),
                sessionDate,
                scheduledStartAt
        );
    }

    private QueueSession pauseAsBusinessAdmin(UUID sessionId, UUID userId) {
        return queueSessionService.pauseSession(
                sessionId, userId, authorities("ROLE_BUSINESS_ADMIN")
        );
    }

    private QueueSession resumeAsBusinessAdmin(UUID sessionId, UUID userId) {
        return queueSessionService.resumeSession(
                sessionId, userId, authorities("ROLE_BUSINESS_ADMIN")
        );
    }

    private QueueSession closeAsBusinessAdmin(UUID sessionId, UUID userId) {
        return queueSessionService.closeSession(
                sessionId, userId, authorities("ROLE_BUSINESS_ADMIN")
        );
    }

    private QueueSession cancelAsBusinessAdmin(
            UUID sessionId,
            UUID userId,
            String reason
    ) {
        return queueSessionService.cancelSession(
                sessionId,
                userId,
                authorities("ROLE_BUSINESS_ADMIN"),
                reason
        );
    }

    private Collection<GrantedAuthority> authorities(String... roles) {
        return java.util.Arrays.stream(roles)
                .map(SimpleGrantedAuthority::new)
                .map(authority -> (GrantedAuthority) authority)
                .toList();
    }

    private QueueEntryRepository.SessionOccupiedPlaces occupiedPlaces(UUID sessionId, long count) {
        QueueEntryRepository.SessionOccupiedPlaces result = org.mockito.Mockito
                .mock(QueueEntryRepository.SessionOccupiedPlaces.class);
        when(result.getSessionId()).thenReturn(sessionId);
        when(result.getOccupiedPlaces()).thenReturn(count);
        return result;
    }

    private Queue createQueue(UUID ownerId) {
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setId(UUID.randomUUID());
        business.setCreatedByUserId(ownerId);
        business.setName("Test Business");
        business.setTimezone("Asia/Colombo");

        Queue queue = BeanUtils.instantiateClass(Queue.class);
        queue.setId(UUID.randomUUID());
        queue.setBusiness(business);
        queue.setName("General");
        queue.setMaxCapacity(50);
        queue.setAverageServiceTimeMinutes(10);
        queue.setActive(true);
        return queue;
    }

    private QueueSession createSession(Queue queue, QueueSessionStatus status) {
        QueueSession session = BeanUtils.instantiateClass(QueueSession.class);
        session.setId(UUID.randomUUID());
        session.setQueue(queue);
        session.setSessionDate(SESSION_DATE);
        session.setScheduledStartAt(SESSION_DATE.atStartOfDay(BUSINESS_ZONE).toInstant());
        session.setCapacity(queue.getMaxCapacity());
        session.setStatus(status);
        session.setNextTicketNumber(1);
        return session;
    }

    private QueueEntry createEntry(QueueEntryStatus status) {
        QueueEntry entry = BeanUtils.instantiateClass(QueueEntry.class);
        entry.setId(UUID.randomUUID());
        entry.setStatus(status);
        return entry;
    }

    private QueueEntry createEntry(QueueEntryStatus status, int ticketNumber) {
        QueueEntry entry = createEntry(status);
        entry.setTicketNumber(ticketNumber);
        entry.setTicketCode("T" + ticketNumber);
        return entry;
    }

    private QueueEntry createEntry(
            QueueSession session,
            QueueEntryStatus status,
            int ticketNumber
    ) {
        QueueEntry entry = createEntry(status, ticketNumber);
        entry.setSession(session);
        entry.setCustomerUserId(UUID.randomUUID());
        return entry;
    }
}
