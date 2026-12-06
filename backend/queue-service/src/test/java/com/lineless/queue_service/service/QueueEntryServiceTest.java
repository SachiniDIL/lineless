package com.lineless.queue_service.service;

import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.OutboxEvent;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.entity.QueueEntry;
import com.lineless.queue_service.entity.QueueOperation;
import com.lineless.queue_service.entity.QueueSession;
import com.lineless.queue_service.dto.responses.MyQueueEntryResponse;
import com.lineless.queue_service.dto.responses.QueueSessionSummaryResponse;
import com.lineless.queue_service.dto.responses.SessionQueueEntryResponse;
import com.lineless.queue_service.enums.QueueEntryStatus;
import com.lineless.queue_service.enums.QueueOperationType;
import com.lineless.queue_service.enums.QueueSessionStatus;
import com.lineless.queue_service.exception.QueueAccessDeniedException;
import com.lineless.queue_service.exception.QueueValidationCategory;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.repository.BusinessAdminAssignmentRepository;
import com.lineless.queue_service.repository.OutboxEventRepository;
import com.lineless.queue_service.repository.QueueAdminAssignmentRepository;
import com.lineless.queue_service.repository.QueueEntryRepository;
import com.lineless.queue_service.repository.QueueOperationRepository;
import com.lineless.queue_service.repository.QueueSessionRepository;
import com.lineless.queue_service.security.AuthenticatedUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.beans.BeanUtils;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class QueueEntryServiceTest {

    private static final List<QueueEntryStatus> ACTIVE_STATUSES = List.of(
            QueueEntryStatus.WAITING,
            QueueEntryStatus.CALLED
    );

    @Mock
    private QueueEntryRepository queueEntryRepository;

    @Mock
    private QueueSessionRepository queueSessionRepository;

    @Mock
    private QueueOperationRepository queueOperationRepository;

    @Mock
    private OutboxEventRepository outboxEventRepository;

    @Mock
    private BusinessAdminAssignmentRepository businessAdminAssignmentRepository;

    @Mock
    private QueueAdminAssignmentRepository queueAdminAssignmentRepository;

    @Mock
    private AuthenticatedUser authenticatedUser;

    private QueueEntryService queueEntryService;
    private UUID authenticatedCustomerId;

    private static final Instant CALL_TIME = Instant.parse("2031-03-10T08:30:00Z");

    @BeforeEach
    void setUp() {
        queueEntryService = new QueueEntryService(
                queueEntryRepository,
                queueSessionRepository,
                queueOperationRepository,
                outboxEventRepository,
                Clock.fixed(CALL_TIME, ZoneOffset.UTC),
                createAuthorizationService(),
                authenticatedUser
        );
        lenient().when(authenticatedUser.getUserId()).thenAnswer(invocation -> {
            if (authenticatedCustomerId == null) {
                throw new AuthenticationCredentialsNotFoundException(
                        "A validated JWT authentication is required"
                );
            }
            return authenticatedCustomerId;
        });
        lenient().when(businessAdminAssignmentRepository.existsActiveAssignment(any(), any()))
                .thenReturn(true);
        lenient().when(queueAdminAssignmentRepository.existsActiveAssignment(any(), any(), any()))
                .thenReturn(true);
        lenient().when(queueEntryRepository.saveAndFlush(any(QueueEntry.class)))
                .thenAnswer(invocation -> {
                    QueueEntry entry = invocation.getArgument(0);
                    if (entry.getId() == null) {
                        entry.setId(UUID.randomUUID());
                    }
                    return entry;
                });
        lenient().when(queueSessionRepository.save(any(QueueSession.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(queueEntryRepository.save(any(QueueEntry.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void shouldJoinOpenSessionWithFirstTicketAndAuditAndOutboxEvent() {
        UUID customerUserId = UUID.randomUUID();
        authenticateAs(customerUserId);
        QueueSession session = createSession(10, 1);
        stubJoinChecks(session, customerUserId, 0);

        QueueEntry entry = queueEntryService.joinQueue(session.getId());

        assertThat(entry.getSession()).isSameAs(session);
        assertThat(entry.getCustomerUserId()).isEqualTo(customerUserId);
        assertThat(entry.getTicketNumber()).isEqualTo(1);
        assertThat(entry.getTicketCode()).isEqualTo("Q001");
        assertThat(entry.getStatus()).isEqualTo(QueueEntryStatus.WAITING);
        assertThat(session.getNextTicketNumber()).isEqualTo(2);
        verify(queueEntryRepository)
                .findFirstBySessionIdAndCustomerUserIdAndStatusInOrderByTicketNumberAsc(
                        session.getId(), customerUserId, ACTIVE_STATUSES
                );
        verify(queueEntryRepository).saveAndFlush(entry);
        verify(queueSessionRepository).save(session);

        ArgumentCaptor<QueueOperation> operationCaptor =
                ArgumentCaptor.forClass(QueueOperation.class);
        verify(queueOperationRepository).save(operationCaptor.capture());
        QueueOperation operation = operationCaptor.getValue();
        assertThat(operation.getQueueEntry()).isSameAs(entry);
        assertThat(operation.getOperationType()).isEqualTo(QueueOperationType.JOINED);
        assertThat(operation.getPerformedByUserId()).isEqualTo(customerUserId);

        ArgumentCaptor<OutboxEvent> eventCaptor =
                ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventRepository).save(eventCaptor.capture());
        OutboxEvent event = eventCaptor.getValue();
        assertThat(event.getAggregateType()).isEqualTo("QueueEntry");
        assertThat(event.getAggregateId()).isEqualTo(entry.getId());
        assertThat(event.getEventType()).isEqualTo("QUEUE_ENTRY_JOINED");
        assertThat(event.getPayload().get("entryId").asString())
                .isEqualTo(entry.getId().toString());
        assertThat(event.getPayload().get("sessionId").asString())
                .isEqualTo(session.getId().toString());
        assertThat(event.getPayload().get("queueId").asString())
                .isEqualTo(session.getQueue().getId().toString());
        assertThat(event.getPayload().get("customerUserId").asString())
                .isEqualTo(customerUserId.toString());
        assertThat(event.getPayload().get("ticketNumber").asInt()).isEqualTo(1);
        assertThat(event.getPayload().get("ticketCode").asString()).isEqualTo("Q001");
        assertThat(event.getPayload().get("status").asString()).isEqualTo("WAITING");
    }

    @Test
    void shouldAssignSequentialTicketNumberAndCode() {
        UUID firstCustomerId = UUID.randomUUID();
        UUID secondCustomerId = UUID.randomUUID();
        authenticateAs(firstCustomerId);
        QueueSession session = createSession(10, 1);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        doReturn(Optional.empty()).when(queueEntryRepository)
                .findFirstBySessionIdAndCustomerUserIdAndStatusInOrderByTicketNumberAsc(
                        session.getId(), firstCustomerId, ACTIVE_STATUSES
                );
        doReturn(Optional.empty()).when(queueEntryRepository)
                .findFirstBySessionIdAndCustomerUserIdAndStatusInOrderByTicketNumberAsc(
                        session.getId(), secondCustomerId, ACTIVE_STATUSES
                );
        when(queueEntryRepository.countBySessionIdAndStatusIn(
                session.getId(), ACTIVE_STATUSES
        )).thenReturn(0L, 1L);

        QueueEntry firstEntry = queueEntryService.joinQueue(session.getId());
        authenticateAs(secondCustomerId);
        QueueEntry secondEntry = queueEntryService.joinQueue(session.getId());

        assertThat(firstEntry.getTicketNumber()).isEqualTo(1);
        assertThat(firstEntry.getTicketCode()).isEqualTo("Q001");
        assertThat(secondEntry.getTicketNumber()).isEqualTo(2);
        assertThat(secondEntry.getTicketCode()).isEqualTo("Q002");
        assertThat(session.getNextTicketNumber()).isEqualTo(3);
        verify(queueEntryRepository, org.mockito.Mockito.times(2))
                .saveAndFlush(any(QueueEntry.class));
        verify(queueSessionRepository, org.mockito.Mockito.times(2))
                .save(session);
    }

    @Test
    void shouldFormatTicketNumbersGreaterThan999WithoutTruncating() {
        UUID customerUserId = UUID.randomUUID();
        authenticateAs(customerUserId);
        QueueSession session = createSession(1002, 1000);
        stubJoinChecks(session, customerUserId, 0);

        QueueEntry entry = queueEntryService.joinQueue(session.getId());

        assertThat(entry.getTicketNumber()).isEqualTo(1000);
        assertThat(entry.getTicketCode()).isEqualTo("Q1000");
        assertThat(session.getNextTicketNumber()).isEqualTo(1001);
    }

    @Test
    void shouldRejectMissingSessionId() {
        assertThatThrownBy(() -> queueEntryService.joinQueue(null))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("session ID");

        verifyNoInteractions(
                queueSessionRepository,
                queueEntryRepository,
                queueOperationRepository,
                outboxEventRepository
        );
    }

    @Test
    void shouldRejectJoinWhenAuthenticationIsMissingBeforeDatabaseAccess() {
        assertThatThrownBy(() -> queueEntryService.joinQueue(UUID.randomUUID()))
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        verifyNoInteractions(
                queueSessionRepository,
                queueEntryRepository,
                queueOperationRepository,
                outboxEventRepository
        );
    }

    @Test
    void shouldRejectUnknownSession() {
        UUID sessionId = UUID.randomUUID();
        authenticateAs(UUID.randomUUID());
        when(queueSessionRepository.findByIdForUpdate(sessionId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> queueEntryService.joinQueue(sessionId))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue session not found");

        verifyNoCreatedRecords();
    }

    @Test
    void shouldRejectJoiningNonOpenSessions() {
        UUID customerUserId = UUID.randomUUID();
        authenticateAs(customerUserId);
        for (QueueSessionStatus status : List.of(
                QueueSessionStatus.PAUSED,
                QueueSessionStatus.CLOSED,
                QueueSessionStatus.CANCELLED
        )) {
            QueueSession session = createSession(10, 1);
            session.setStatus(status);
            when(queueSessionRepository.findByIdForUpdate(session.getId()))
                    .thenReturn(Optional.of(session));

            assertThatThrownBy(() -> queueEntryService.joinQueue(
                    session.getId()
            )).isInstanceOf(QueueValidationException.class)
                    .hasMessageContaining(status.name());
        }

        verifyNoCreatedRecords();
        verifyNoInteractions(queueEntryRepository, queueOperationRepository, outboxEventRepository);
    }

    @Test
    void shouldRejectCustomerWithAnExistingActiveEntry() {
        UUID customerUserId = UUID.randomUUID();
        authenticateAs(customerUserId);
        for (QueueEntryStatus status : ACTIVE_STATUSES) {
            QueueSession session = createSession(10, 1);
            when(queueSessionRepository.findByIdForUpdate(session.getId()))
                    .thenReturn(Optional.of(session));
            when(queueEntryRepository
                    .findFirstBySessionIdAndCustomerUserIdAndStatusInOrderByTicketNumberAsc(
                            session.getId(), customerUserId, ACTIVE_STATUSES
                    ))
                    .thenReturn(Optional.of(createEntry(session, customerUserId, status)));

            assertThatThrownBy(() -> queueEntryService.joinQueue(
                    session.getId()
            )).isInstanceOf(QueueValidationException.class)
                    .hasMessageContaining("already has an active entry");
        }

        verify(queueEntryRepository, never()).countBySessionIdAndStatusIn(any(), any());
        verifyNoCreatedRecords();
    }

    @Test
    void shouldAllowCustomerToRejoinAfterPreviousEntryIsNoLongerActive() {
        UUID customerUserId = UUID.randomUUID();
        authenticateAs(customerUserId);
        for (QueueEntryStatus previousStatus : List.of(
                QueueEntryStatus.COMPLETED,
                QueueEntryStatus.SKIPPED,
                QueueEntryStatus.LEFT,
                QueueEntryStatus.CANCELLED
        )) {
            QueueSession session = createSession(10, 1);
            QueueEntry previousEntry = createEntry(session, customerUserId, previousStatus);
            when(queueSessionRepository.findByIdForUpdate(session.getId()))
                    .thenReturn(Optional.of(session));
            when(queueEntryRepository
                    .findFirstBySessionIdAndCustomerUserIdAndStatusInOrderByTicketNumberAsc(
                            session.getId(), customerUserId, ACTIVE_STATUSES
                    ))
                    .thenAnswer(invocation -> ACTIVE_STATUSES.contains(previousEntry.getStatus())
                            ? Optional.of(previousEntry)
                            : Optional.empty());
            when(queueEntryRepository.countBySessionIdAndStatusIn(
                    session.getId(), ACTIVE_STATUSES
            )).thenReturn(0L);

            QueueEntry entry = queueEntryService.joinQueue(session.getId());
            assertThat(entry.getStatus()).isEqualTo(QueueEntryStatus.WAITING);
            assertThat(previousEntry.getStatus()).isEqualTo(previousStatus);
        }

        verify(queueEntryRepository, org.mockito.Mockito.times(4))
                .saveAndFlush(any(QueueEntry.class));
        verify(queueOperationRepository, org.mockito.Mockito.times(4))
                .save(any(QueueOperation.class));
        verify(outboxEventRepository, org.mockito.Mockito.times(4))
                .save(any(OutboxEvent.class));
    }

    @Test
    void shouldRejectJoiningWhenSessionIsFull() {
        UUID customerUserId = UUID.randomUUID();
        authenticateAs(customerUserId);
        QueueSession session = createSession(2, 3);
        stubCustomerHasNoActiveEntry(session, customerUserId);
        when(queueEntryRepository.countBySessionIdAndStatusIn(
                session.getId(), ACTIVE_STATUSES
        )).thenReturn(2L);

        assertThatThrownBy(() -> queueEntryService.joinQueue(session.getId()))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("capacity");

        verifyNoCreatedRecords();
    }

    @Test
    void shouldJoinWhenCapacityIsAvailable() {
        UUID customerUserId = UUID.randomUUID();
        authenticateAs(customerUserId);
        QueueSession session = createSession(3, 4);
        stubJoinChecks(session, customerUserId, 2);

        QueueEntry entry = queueEntryService.joinQueue(session.getId());

        assertThat(entry.getTicketNumber()).isEqualTo(4);
        assertThat(session.getNextTicketNumber()).isEqualTo(5);
        verify(queueEntryRepository).countBySessionIdAndStatusIn(
                session.getId(), ACTIVE_STATUSES
        );
        verify(queueEntryRepository).saveAndFlush(entry);
    }

    @Test
    void shouldCallLowestWaitingTicketAndCreateAuditAndOutboxEvent() {
        UUID administratorUserId = UUID.randomUUID();
        QueueSession session = createSession(10, 1);
        session.setScheduledStartAt(CALL_TIME);
        QueueEntry lowestTicket = createQueueEntry(
                session, 4, QueueEntryStatus.WAITING
        );
        createQueueEntry(session, 8, QueueEntryStatus.WAITING);
        createQueueEntry(session, 12, QueueEntryStatus.WAITING);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                session.getId(), QueueEntryStatus.CALLED
        )).thenReturn(Optional.empty());
        when(queueEntryRepository.findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                session.getId(), QueueEntryStatus.WAITING
        )).thenReturn(Optional.of(lowestTicket));

        QueueEntry calledEntry = callNext(
                session.getId(), administratorUserId
        );

        assertThat(calledEntry).isSameAs(lowestTicket);
        assertThat(calledEntry.getStatus()).isEqualTo(QueueEntryStatus.CALLED);
        assertThat(calledEntry.getCalledAt()).isEqualTo(CALL_TIME);
        verify(queueEntryRepository).save(lowestTicket);

        ArgumentCaptor<QueueOperation> operationCaptor =
                ArgumentCaptor.forClass(QueueOperation.class);
        verify(queueOperationRepository).save(operationCaptor.capture());
        assertThat(operationCaptor.getValue().getQueueEntry()).isSameAs(lowestTicket);
        assertThat(operationCaptor.getValue().getOperationType())
                .isEqualTo(QueueOperationType.CALLED);
        assertThat(operationCaptor.getValue().getPerformedByUserId())
                .isEqualTo(administratorUserId);

        ArgumentCaptor<OutboxEvent> eventCaptor =
                ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventRepository).save(eventCaptor.capture());
        OutboxEvent event = eventCaptor.getValue();
        assertThat(event.getAggregateType()).isEqualTo("QueueEntry");
        assertThat(event.getAggregateId()).isEqualTo(lowestTicket.getId());
        assertThat(event.getEventType()).isEqualTo("QUEUE_ENTRY_CALLED");
        assertThat(event.getPayload().get("entryId").asString())
                .isEqualTo(lowestTicket.getId().toString());
        assertThat(event.getPayload().get("sessionId").asString())
                .isEqualTo(session.getId().toString());
        assertThat(event.getPayload().get("queueId").asString())
                .isEqualTo(session.getQueue().getId().toString());
        assertThat(event.getPayload().get("customerUserId").asString())
                .isEqualTo(lowestTicket.getCustomerUserId().toString());
        assertThat(event.getPayload().get("ticketNumber").asInt()).isEqualTo(4);
        assertThat(event.getPayload().get("ticketCode").asString()).isEqualTo("Q004");
        assertThat(event.getPayload().get("status").asString()).isEqualTo("CALLED");

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(
                queueSessionRepository,
                queueEntryRepository
        );
        inOrder.verify(queueSessionRepository).findByIdForUpdate(session.getId());
        inOrder.verify(queueEntryRepository).findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                session.getId(), QueueEntryStatus.CALLED
        );
        inOrder.verify(queueEntryRepository).findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                session.getId(), QueueEntryStatus.WAITING
        );
    }

    @Test
    void shouldAllowCallingExactlyAtScheduledStartTime() {
        QueueSession session = createSession(10, 1);
        session.setScheduledStartAt(CALL_TIME);
        stubCallNext(session, Optional.of(createQueueEntry(
                session, 1, QueueEntryStatus.WAITING
        )));

        QueueEntry result = callNext(
                session.getId(), UUID.randomUUID()
        );

        assertThat(result.getCalledAt()).isEqualTo(CALL_TIME);
    }

    @Test
    void shouldAllowCallingAfterScheduledStartTime() {
        Instant afterStart = CALL_TIME.plusSeconds(1);
        queueEntryService = new QueueEntryService(
                queueEntryRepository,
                queueSessionRepository,
                queueOperationRepository,
                outboxEventRepository,
                Clock.fixed(afterStart, ZoneOffset.UTC),
                createAuthorizationService(),
                authenticatedUser
        );
        QueueSession session = createSession(10, 1);
        session.setScheduledStartAt(CALL_TIME);
        stubCallNext(session, Optional.of(createQueueEntry(
                session, 1, QueueEntryStatus.WAITING
        )));

        QueueEntry result = callNext(
                session.getId(), UUID.randomUUID()
        );

        assertThat(result.getCalledAt()).isEqualTo(afterStart);
    }

    @Test
    void shouldRejectCallingBeforeScheduledStartTime() {
        queueEntryService = new QueueEntryService(
                queueEntryRepository,
                queueSessionRepository,
                queueOperationRepository,
                outboxEventRepository,
                Clock.fixed(CALL_TIME.minusNanos(1), ZoneOffset.UTC),
                createAuthorizationService(),
                authenticatedUser
        );
        QueueSession session = createSession(10, 1);
        session.setScheduledStartAt(CALL_TIME);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));

        assertThatThrownBy(() -> callNext(
                session.getId(), UUID.randomUUID()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("before the session starts");

        verifyNoCallWrites();
        verifyNoInteractions(queueEntryRepository);
    }

    @Test
    void shouldRejectCallingWhenAnEntryIsAlreadyCalled() {
        QueueSession session = createSession(10, 1);
        session.setScheduledStartAt(CALL_TIME);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                session.getId(), QueueEntryStatus.CALLED
        )).thenReturn(Optional.of(createQueueEntry(
                session, 2, QueueEntryStatus.CALLED
        )));

        assertThatThrownBy(() -> callNext(
                session.getId(), UUID.randomUUID()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("already being called");

        verify(queueEntryRepository, never())
                .findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                        session.getId(), QueueEntryStatus.WAITING
                );
        verifyNoCallWrites();
    }

    @Test
    void shouldRejectCallingWhenNoWaitingEntriesExist() {
        QueueSession session = createSession(10, 1);
        session.setScheduledStartAt(CALL_TIME);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                session.getId(), QueueEntryStatus.CALLED
        )).thenReturn(Optional.empty());
        when(queueEntryRepository.findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                session.getId(), QueueEntryStatus.WAITING
        )).thenReturn(Optional.empty());

        assertThatThrownBy(() -> callNext(
                session.getId(), UUID.randomUUID()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("No waiting queue entries");

        verifyNoCallWrites();
    }

    @Test
    void shouldRejectCallForMissingSession() {
        UUID sessionId = UUID.randomUUID();
        when(queueSessionRepository.findByIdForUpdate(sessionId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> callNext(
                sessionId, UUID.randomUUID()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue session not found");

        verifyNoCallWrites();
        verifyNoInteractions(queueEntryRepository);
    }

    @Test
    void shouldRejectCallForNonOpenSession() {
        for (QueueSessionStatus status : List.of(
                QueueSessionStatus.PAUSED,
                QueueSessionStatus.CLOSED,
                QueueSessionStatus.CANCELLED
        )) {
            QueueSession session = createSession(10, 1);
            session.setStatus(status);
            when(queueSessionRepository.findByIdForUpdate(session.getId()))
                    .thenReturn(Optional.of(session));

            assertThatThrownBy(() -> callNext(
                    session.getId(), UUID.randomUUID()
            )).isInstanceOf(QueueValidationException.class)
                    .hasMessageContaining(status.name());
        }

        verifyNoCallWrites();
        verifyNoInteractions(queueEntryRepository);
    }

    @Test
    void shouldRejectCallWhenSessionOrAdministratorIdIsMissing() {
        assertThatThrownBy(() -> callNext(null, UUID.randomUUID()))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("session ID");
        assertThatThrownBy(() -> callNext(UUID.randomUUID(), null))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("administrator user ID");

        verifyNoInteractions(
                queueSessionRepository,
                queueEntryRepository,
                queueOperationRepository,
                outboxEventRepository
        );
    }

    @Test
    void shouldCompleteCalledEntryAndCreateAuditAndOutboxEvent() {
        UUID administratorUserId = UUID.randomUUID();
        QueueSession session = createSession(10, 1);
        QueueEntry entry = createQueueEntry(session, 5, QueueEntryStatus.CALLED);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findByIdAndSessionId(entry.getId(), session.getId()))
                .thenReturn(Optional.of(entry));

        QueueEntry completedEntry = completeEntry(
                session.getId(),
                entry.getId(),
                administratorUserId
        );

        assertThat(completedEntry).isSameAs(entry);
        assertThat(completedEntry.getStatus()).isEqualTo(QueueEntryStatus.COMPLETED);
        assertThat(completedEntry.getCompletedAt()).isEqualTo(CALL_TIME);
        verify(queueEntryRepository).save(entry);

        ArgumentCaptor<QueueOperation> operationCaptor =
                ArgumentCaptor.forClass(QueueOperation.class);
        verify(queueOperationRepository).save(operationCaptor.capture());
        assertThat(operationCaptor.getValue().getQueueEntry()).isSameAs(entry);
        assertThat(operationCaptor.getValue().getOperationType())
                .isEqualTo(QueueOperationType.COMPLETED);
        assertThat(operationCaptor.getValue().getPerformedByUserId())
                .isEqualTo(administratorUserId);

        ArgumentCaptor<OutboxEvent> eventCaptor =
                ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventRepository).save(eventCaptor.capture());
        OutboxEvent event = eventCaptor.getValue();
        assertThat(event.getAggregateType()).isEqualTo("QueueEntry");
        assertThat(event.getAggregateId()).isEqualTo(entry.getId());
        assertThat(event.getEventType()).isEqualTo("QUEUE_ENTRY_COMPLETED");
        assertThat(event.getPayload().get("entryId").asString())
                .isEqualTo(entry.getId().toString());
        assertThat(event.getPayload().get("sessionId").asString())
                .isEqualTo(session.getId().toString());
        assertThat(event.getPayload().get("queueId").asString())
                .isEqualTo(session.getQueue().getId().toString());
        assertThat(event.getPayload().get("customerUserId").asString())
                .isEqualTo(entry.getCustomerUserId().toString());
        assertThat(event.getPayload().get("ticketNumber").asInt()).isEqualTo(5);
        assertThat(event.getPayload().get("ticketCode").asString()).isEqualTo("Q005");
        assertThat(event.getPayload().get("status").asString()).isEqualTo("COMPLETED");

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(
                queueSessionRepository,
                queueEntryRepository
        );
        inOrder.verify(queueSessionRepository)
                .findByIdForUpdate(session.getId());
        inOrder.verify(queueEntryRepository)
                .findByIdAndSessionId(entry.getId(), session.getId());
    }

    @Test
    void shouldRejectCompletingWhenAnyIdIsMissing() {
        UUID sessionId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();
        UUID administratorUserId = UUID.randomUUID();

        assertThatThrownBy(() -> completeEntry(
                null, entryId, administratorUserId
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("session ID");
        assertThatThrownBy(() -> completeEntry(
                sessionId, null, administratorUserId
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("entry ID");
        assertThatThrownBy(() -> completeEntry(
                sessionId, entryId, null
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("administrator user ID");

        verifyNoInteractions(
                queueSessionRepository,
                queueEntryRepository,
                queueOperationRepository,
                outboxEventRepository
        );
    }

    @Test
    void shouldRejectCompletingWhenSessionIsMissing() {
        UUID sessionId = UUID.randomUUID();
        when(queueSessionRepository.findByIdForUpdate(sessionId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> completeEntry(
                sessionId, UUID.randomUUID(), UUID.randomUUID()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue session not found");

        verifyNoCallWrites();
        verifyNoInteractions(queueEntryRepository);
    }

    @Test
    void shouldRejectCompletingWhenSessionIsNotOpen() {
        for (QueueSessionStatus status : List.of(
                QueueSessionStatus.PAUSED,
                QueueSessionStatus.CLOSED,
                QueueSessionStatus.CANCELLED
        )) {
            QueueSession session = createSession(10, 1);
            session.setStatus(status);
            when(queueSessionRepository.findByIdForUpdate(session.getId()))
                    .thenReturn(Optional.of(session));

            assertThatThrownBy(() -> completeEntry(
                    session.getId(), UUID.randomUUID(), UUID.randomUUID()
            )).isInstanceOf(QueueValidationException.class)
                    .hasMessageContaining(status.name());
        }

        verifyNoCallWrites();
        verifyNoInteractions(queueEntryRepository);
    }

    @Test
    void shouldRejectCompletingEntryNotFoundInSession() {
        QueueSession session = createSession(10, 1);
        UUID entryId = UUID.randomUUID();
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findByIdAndSessionId(entryId, session.getId()))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> completeEntry(
                session.getId(), entryId, UUID.randomUUID()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue entry not found in session");

        verifyNoCallWrites();
    }

    @Test
    void shouldRejectCompletingEntryUnlessItsStatusIsCalled() {
        for (QueueEntryStatus status : List.of(
                QueueEntryStatus.WAITING,
                QueueEntryStatus.COMPLETED,
                QueueEntryStatus.SKIPPED,
                QueueEntryStatus.LEFT,
                QueueEntryStatus.CANCELLED
        )) {
            QueueSession session = createSession(10, 1);
            QueueEntry entry = createQueueEntry(session, 5, status);
            when(queueSessionRepository.findByIdForUpdate(session.getId()))
                    .thenReturn(Optional.of(session));
            doReturn(Optional.of(entry)).when(queueEntryRepository)
                    .findByIdAndSessionId(entry.getId(), session.getId());

            assertThatThrownBy(() -> completeEntry(
                    session.getId(), entry.getId(), UUID.randomUUID()
            )).isInstanceOf(QueueValidationException.class)
                    .hasMessageContaining(status.name());
        }

        verifyNoCallWrites();
    }

    @Test
    void shouldSkipCalledEntryAndCreateAuditAndOutboxEvent() {
        UUID administratorUserId = UUID.randomUUID();
        QueueSession session = createSession(10, 1);
        QueueEntry entry = createQueueEntry(session, 6, QueueEntryStatus.CALLED);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findByIdAndSessionId(entry.getId(), session.getId()))
                .thenReturn(Optional.of(entry));

        QueueEntry skippedEntry = skipEntry(
                session.getId(), entry.getId(), administratorUserId
        );

        assertThat(skippedEntry).isSameAs(entry);
        assertThat(skippedEntry.getStatus()).isEqualTo(QueueEntryStatus.SKIPPED);
        verify(queueEntryRepository).save(entry);

        ArgumentCaptor<QueueOperation> operationCaptor =
                ArgumentCaptor.forClass(QueueOperation.class);
        verify(queueOperationRepository).save(operationCaptor.capture());
        assertThat(operationCaptor.getValue().getQueueEntry()).isSameAs(entry);
        assertThat(operationCaptor.getValue().getOperationType())
                .isEqualTo(QueueOperationType.SKIPPED);
        assertThat(operationCaptor.getValue().getPerformedByUserId())
                .isEqualTo(administratorUserId);

        ArgumentCaptor<OutboxEvent> eventCaptor =
                ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventRepository).save(eventCaptor.capture());
        OutboxEvent event = eventCaptor.getValue();
        assertThat(event.getAggregateType()).isEqualTo("QueueEntry");
        assertThat(event.getAggregateId()).isEqualTo(entry.getId());
        assertThat(event.getEventType()).isEqualTo("QUEUE_ENTRY_SKIPPED");
        assertThat(event.getPayload().get("entryId").asString())
                .isEqualTo(entry.getId().toString());
        assertThat(event.getPayload().get("sessionId").asString())
                .isEqualTo(session.getId().toString());
        assertThat(event.getPayload().get("queueId").asString())
                .isEqualTo(session.getQueue().getId().toString());
        assertThat(event.getPayload().get("customerUserId").asString())
                .isEqualTo(entry.getCustomerUserId().toString());
        assertThat(event.getPayload().get("ticketNumber").asInt()).isEqualTo(6);
        assertThat(event.getPayload().get("ticketCode").asString()).isEqualTo("Q006");
        assertThat(event.getPayload().get("status").asString()).isEqualTo("SKIPPED");

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(
                queueSessionRepository,
                queueEntryRepository
        );
        inOrder.verify(queueSessionRepository)
                .findByIdForUpdate(session.getId());
        inOrder.verify(queueEntryRepository)
                .findByIdAndSessionId(entry.getId(), session.getId());
    }

    @Test
    void shouldRejectSkippingWhenAnyIdIsMissing() {
        UUID sessionId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();
        UUID administratorUserId = UUID.randomUUID();

        assertThatThrownBy(() -> skipEntry(
                null, entryId, administratorUserId
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("session ID");
        assertThatThrownBy(() -> skipEntry(
                sessionId, null, administratorUserId
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("entry ID");
        assertThatThrownBy(() -> skipEntry(
                sessionId, entryId, null
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("administrator user ID");

        verifyNoInteractions(
                queueSessionRepository,
                queueEntryRepository,
                queueOperationRepository,
                outboxEventRepository
        );
    }

    @Test
    void shouldRejectSkippingWhenSessionIsMissing() {
        UUID sessionId = UUID.randomUUID();
        when(queueSessionRepository.findByIdForUpdate(sessionId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> skipEntry(
                sessionId, UUID.randomUUID(), UUID.randomUUID()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue session not found");

        verifyNoCallWrites();
        verifyNoInteractions(queueEntryRepository);
    }

    @Test
    void shouldRejectSkippingWhenSessionIsNotOpen() {
        for (QueueSessionStatus status : List.of(
                QueueSessionStatus.PAUSED,
                QueueSessionStatus.CLOSED,
                QueueSessionStatus.CANCELLED
        )) {
            QueueSession session = createSession(10, 1);
            session.setStatus(status);
            when(queueSessionRepository.findByIdForUpdate(session.getId()))
                    .thenReturn(Optional.of(session));

            assertThatThrownBy(() -> skipEntry(
                    session.getId(), UUID.randomUUID(), UUID.randomUUID()
            )).isInstanceOf(QueueValidationException.class)
                    .hasMessageContaining(status.name());
        }

        verifyNoCallWrites();
        verifyNoInteractions(queueEntryRepository);
    }

    @Test
    void shouldRejectSkippingEntryNotBelongingToSession() {
        QueueSession session = createSession(10, 1);
        UUID entryId = UUID.randomUUID();
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findByIdAndSessionId(entryId, session.getId()))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> skipEntry(
                session.getId(), entryId, UUID.randomUUID()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue entry not found in session");

        verifyNoCallWrites();
    }

    @Test
    void shouldRejectSkippingEntryUnlessItsStatusIsCalled() {
        for (QueueEntryStatus status : List.of(
                QueueEntryStatus.WAITING,
                QueueEntryStatus.COMPLETED,
                QueueEntryStatus.SKIPPED,
                QueueEntryStatus.LEFT,
                QueueEntryStatus.CANCELLED
        )) {
            QueueSession session = createSession(10, 1);
            QueueEntry entry = createQueueEntry(session, 6, status);
            when(queueSessionRepository.findByIdForUpdate(session.getId()))
                    .thenReturn(Optional.of(session));
            doReturn(Optional.of(entry)).when(queueEntryRepository)
                    .findByIdAndSessionId(entry.getId(), session.getId());

            assertThatThrownBy(() -> skipEntry(
                    session.getId(), entry.getId(), UUID.randomUUID()
            )).isInstanceOf(QueueValidationException.class)
                    .hasMessageContaining(status.name());
        }

        verifyNoCallWrites();
    }

    @Test
    void shouldLeaveWaitingEntryAndCreateAuditAndOutboxEvent() {
        UUID customerUserId = UUID.randomUUID();
        authenticateAs(customerUserId);
        QueueSession session = createSession(10, 1);
        QueueEntry entry = createQueueEntry(session, 7, QueueEntryStatus.WAITING);
        entry.setCustomerUserId(customerUserId);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findByIdAndSessionId(entry.getId(), session.getId()))
                .thenReturn(Optional.of(entry));

        QueueEntry leftEntry = queueEntryService.leaveQueue(session.getId(), entry.getId());

        assertThat(leftEntry).isSameAs(entry);
        assertThat(leftEntry.getStatus()).isEqualTo(QueueEntryStatus.LEFT);
        verify(queueEntryRepository).save(entry);

        ArgumentCaptor<QueueOperation> operationCaptor =
                ArgumentCaptor.forClass(QueueOperation.class);
        verify(queueOperationRepository).save(operationCaptor.capture());
        assertThat(operationCaptor.getValue().getQueueEntry()).isSameAs(entry);
        assertThat(operationCaptor.getValue().getOperationType())
                .isEqualTo(QueueOperationType.LEFT);
        assertThat(operationCaptor.getValue().getPerformedByUserId())
                .isEqualTo(customerUserId);

        ArgumentCaptor<OutboxEvent> eventCaptor =
                ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventRepository).save(eventCaptor.capture());
        OutboxEvent event = eventCaptor.getValue();
        assertThat(event.getAggregateType()).isEqualTo("QueueEntry");
        assertThat(event.getAggregateId()).isEqualTo(entry.getId());
        assertThat(event.getEventType()).isEqualTo("QUEUE_ENTRY_LEFT");
        assertThat(event.getPayload().get("entryId").asString())
                .isEqualTo(entry.getId().toString());
        assertThat(event.getPayload().get("sessionId").asString())
                .isEqualTo(session.getId().toString());
        assertThat(event.getPayload().get("queueId").asString())
                .isEqualTo(session.getQueue().getId().toString());
        assertThat(event.getPayload().get("customerUserId").asString())
                .isEqualTo(customerUserId.toString());
        assertThat(event.getPayload().get("ticketNumber").asInt()).isEqualTo(7);
        assertThat(event.getPayload().get("ticketCode").asString()).isEqualTo("Q007");
        assertThat(event.getPayload().get("status").asString()).isEqualTo("LEFT");

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(
                queueSessionRepository,
                queueEntryRepository
        );
        inOrder.verify(queueSessionRepository)
                .findByIdForUpdate(session.getId());
        inOrder.verify(queueEntryRepository)
                .findByIdAndSessionId(entry.getId(), session.getId());
    }

    @Test
    void shouldRejectLeavingWhenSessionOrEntryIdIsMissing() {
        UUID sessionId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();

        assertThatThrownBy(() -> queueEntryService.leaveQueue(
                null, entryId
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("session ID");
        assertThatThrownBy(() -> queueEntryService.leaveQueue(
                sessionId, null
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("entry ID");

        verifyNoInteractions(
                queueSessionRepository,
                queueEntryRepository,
                queueOperationRepository,
                outboxEventRepository
        );
    }

    @Test
    void shouldRejectLeaveWhenAuthenticationIsMissingBeforeDatabaseAccess() {
        assertThatThrownBy(() -> queueEntryService.leaveQueue(
                UUID.randomUUID(), UUID.randomUUID()
        )).isInstanceOf(AuthenticationCredentialsNotFoundException.class);

        verifyNoInteractions(
                queueSessionRepository,
                queueEntryRepository,
                queueOperationRepository,
                outboxEventRepository
        );
    }

    @Test
    void shouldRejectLeavingWhenSessionIsMissing() {
        UUID sessionId = UUID.randomUUID();
        authenticateAs(UUID.randomUUID());
        when(queueSessionRepository.findByIdForUpdate(sessionId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> queueEntryService.leaveQueue(
                sessionId, UUID.randomUUID()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue session not found");

        verifyNoCallWrites();
        verifyNoInteractions(queueEntryRepository);
    }

    @Test
    void shouldRejectLeavingWhenSessionIsNotOpen() {
        authenticateAs(UUID.randomUUID());
        for (QueueSessionStatus status : List.of(
                QueueSessionStatus.PAUSED,
                QueueSessionStatus.CLOSED,
                QueueSessionStatus.CANCELLED
        )) {
            QueueSession session = createSession(10, 1);
            session.setStatus(status);
            when(queueSessionRepository.findByIdForUpdate(session.getId()))
                    .thenReturn(Optional.of(session));

            assertThatThrownBy(() -> queueEntryService.leaveQueue(
                    session.getId(), UUID.randomUUID()
            )).isInstanceOf(QueueValidationException.class)
                    .hasMessageContaining(status.name());
        }

        verifyNoCallWrites();
        verifyNoInteractions(queueEntryRepository);
    }

    @Test
    void shouldRejectLeavingEntryNotFoundInSession() {
        authenticateAs(UUID.randomUUID());
        QueueSession session = createSession(10, 1);
        UUID entryId = UUID.randomUUID();
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findByIdAndSessionId(entryId, session.getId()))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> queueEntryService.leaveQueue(
                session.getId(), entryId
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue entry not found in session");

        verifyNoCallWrites();
    }

    @Test
    void shouldRejectLeavingEntryOwnedByAnotherCustomer() {
        UUID customerUserId = UUID.randomUUID();
        UUID entryOwnerId = UUID.randomUUID();
        authenticateAs(customerUserId);
        QueueSession session = createSession(10, 1);
        QueueEntry entry = createQueueEntry(session, 3, QueueEntryStatus.WAITING);
        entry.setCustomerUserId(entryOwnerId);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findByIdAndSessionId(entry.getId(), session.getId()))
                .thenReturn(Optional.of(entry));

        assertThatThrownBy(() -> queueEntryService.leaveQueue(
                session.getId(), entry.getId()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("does not belong to this customer");

        verifyNoCallWrites();
    }

    @Test
    void shouldRejectLeavingEntryUnlessItsStatusIsWaiting() {
        UUID customerUserId = UUID.randomUUID();
        authenticateAs(customerUserId);
        for (QueueEntryStatus status : List.of(
                QueueEntryStatus.CALLED,
                QueueEntryStatus.COMPLETED,
                QueueEntryStatus.SKIPPED,
                QueueEntryStatus.LEFT,
                QueueEntryStatus.CANCELLED
        )) {
            QueueSession session = createSession(10, 1);
            QueueEntry entry = createQueueEntry(session, 4, status);
            entry.setCustomerUserId(customerUserId);
            when(queueSessionRepository.findByIdForUpdate(session.getId()))
                    .thenReturn(Optional.of(session));
            doReturn(Optional.of(entry)).when(queueEntryRepository)
                    .findByIdAndSessionId(entry.getId(), session.getId());

            assertThatThrownBy(() -> queueEntryService.leaveQueue(
                    session.getId(), entry.getId()
            )).isInstanceOf(QueueValidationException.class)
                    .hasMessageContaining(status.name());
        }

        verifyNoCallWrites();
    }

    @Test
    void shouldRecallSkippedEntryAndCreateAuditAndOutboxEvent() {
        UUID administratorUserId = UUID.randomUUID();
        QueueSession session = createSession(10, 1);
        QueueEntry entry = createQueueEntry(session, 8, QueueEntryStatus.SKIPPED);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findByIdAndSessionId(entry.getId(), session.getId()))
                .thenReturn(Optional.of(entry));
        when(queueEntryRepository.findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                session.getId(), QueueEntryStatus.CALLED
        )).thenReturn(Optional.empty());

        QueueEntry recalledEntry = recallEntry(
                session.getId(), entry.getId(), administratorUserId
        );

        assertThat(recalledEntry).isSameAs(entry);
        assertThat(recalledEntry.getStatus()).isEqualTo(QueueEntryStatus.CALLED);
        assertThat(recalledEntry.getCalledAt()).isEqualTo(CALL_TIME);
        verify(queueEntryRepository).save(entry);

        ArgumentCaptor<QueueOperation> operationCaptor =
                ArgumentCaptor.forClass(QueueOperation.class);
        verify(queueOperationRepository).save(operationCaptor.capture());
        assertThat(operationCaptor.getValue().getQueueEntry()).isSameAs(entry);
        assertThat(operationCaptor.getValue().getOperationType())
                .isEqualTo(QueueOperationType.RECALLED);
        assertThat(operationCaptor.getValue().getPerformedByUserId())
                .isEqualTo(administratorUserId);

        ArgumentCaptor<OutboxEvent> eventCaptor =
                ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventRepository).save(eventCaptor.capture());
        OutboxEvent event = eventCaptor.getValue();
        assertThat(event.getAggregateType()).isEqualTo("QueueEntry");
        assertThat(event.getAggregateId()).isEqualTo(entry.getId());
        assertThat(event.getEventType()).isEqualTo("QUEUE_ENTRY_RECALLED");
        assertThat(event.getPayload().get("entryId").asString())
                .isEqualTo(entry.getId().toString());
        assertThat(event.getPayload().get("sessionId").asString())
                .isEqualTo(session.getId().toString());
        assertThat(event.getPayload().get("queueId").asString())
                .isEqualTo(session.getQueue().getId().toString());
        assertThat(event.getPayload().get("customerUserId").asString())
                .isEqualTo(entry.getCustomerUserId().toString());
        assertThat(event.getPayload().get("ticketNumber").asInt()).isEqualTo(8);
        assertThat(event.getPayload().get("ticketCode").asString()).isEqualTo("Q008");
        assertThat(event.getPayload().get("status").asString()).isEqualTo("CALLED");

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(
                queueSessionRepository,
                queueEntryRepository
        );
        inOrder.verify(queueSessionRepository)
                .findByIdForUpdate(session.getId());
        inOrder.verify(queueEntryRepository)
                .findByIdAndSessionId(entry.getId(), session.getId());
    }

    @ParameterizedTest
    @EnumSource(AdminOperation.class)
    void shouldAuthorizeBusinessAdminForEveryAdministratorOperation(
            AdminOperation operation
    ) {
        UUID userId = UUID.randomUUID();
        QueueSession session = createSession(10, 1);
        QueueEntry entry = prepareAdministratorOperation(operation, session);

        assertThat(performAdministratorOperation(
                operation, session, entry, userId, authorities("ROLE_BUSINESS_ADMIN")
        )).isNotNull();

        verify(businessAdminAssignmentRepository).existsActiveAssignment(
                userId,
                session.getQueue().getBusiness().getId()
        );
        verifyNoInteractions(queueAdminAssignmentRepository);
    }

    @ParameterizedTest
    @EnumSource(AdminOperation.class)
    void shouldAuthorizeAssignedQueueAdminForEveryAdministratorOperation(
            AdminOperation operation
    ) {
        UUID userId = UUID.randomUUID();
        QueueSession session = createSession(10, 1);
        QueueEntry entry = prepareAdministratorOperation(operation, session);

        assertThat(performAdministratorOperation(
                operation, session, entry, userId, authorities("ROLE_QUEUE_ADMIN")
        )).isNotNull();

        verify(queueAdminAssignmentRepository).existsActiveAssignment(
                userId,
                session.getQueue().getBusiness().getId(),
                session.getQueue().getId()
        );
    }

    @ParameterizedTest
    @EnumSource(AdminOperation.class)
    void shouldDenyQueueAdminForUnassignedQueueAndRevokedAssignments(
            AdminOperation operation
    ) {
        UUID userId = UUID.randomUUID();
        QueueSession session = createSession(10, 1);
        QueueEntry entry = prepareAdministratorOperation(operation, session);
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                userId,
                session.getQueue().getBusiness().getId(),
                session.getQueue().getId()
        )).thenReturn(false);

        assertThatThrownBy(() -> performAdministratorOperation(
                operation, session, entry, userId, authorities("ROLE_QUEUE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);
        verifyNoAdminOperationWrites();
    }

    @ParameterizedTest
    @EnumSource(AdminOperation.class)
    void shouldDenyQueueAdminWhenQueueIsAssignedToAnotherAdministrator(
            AdminOperation operation
    ) {
        UUID userId = UUID.randomUUID();
        UUID otherAdminId = UUID.randomUUID();
        QueueSession session = createSession(10, 1);
        QueueEntry entry = prepareAdministratorOperation(operation, session);
        UUID businessId = session.getQueue().getBusiness().getId();
        UUID queueId = session.getQueue().getId();
        lenient().when(queueAdminAssignmentRepository.existsActiveAssignment(
                otherAdminId, businessId, queueId
        )).thenReturn(true);
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                userId, businessId, queueId
        )).thenReturn(false);

        assertThatThrownBy(() -> performAdministratorOperation(
                operation, session, entry, userId, authorities("ROLE_QUEUE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);
        verify(queueAdminAssignmentRepository).existsActiveAssignment(
                userId, businessId, queueId
        );
        verifyNoAdminOperationWrites();
    }

    @ParameterizedTest
    @EnumSource(AdminOperation.class)
    void shouldDenyQueueAdminForQueueAssignedInAnotherBusiness(
            AdminOperation operation
    ) {
        UUID userId = UUID.randomUUID();
        QueueSession session = createSession(10, 1);
        QueueEntry entry = prepareAdministratorOperation(operation, session);
        UUID otherBusinessId = UUID.randomUUID();
        UUID otherQueueId = UUID.randomUUID();
        assertThat(otherBusinessId).isNotEqualTo(session.getQueue().getBusiness().getId());
        assertThat(otherQueueId).isNotEqualTo(session.getQueue().getId());
        lenient().when(queueAdminAssignmentRepository.existsActiveAssignment(
                userId, otherBusinessId, otherQueueId
        )).thenReturn(true);
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                userId,
                session.getQueue().getBusiness().getId(),
                session.getQueue().getId()
        )).thenReturn(false);

        assertThatThrownBy(() -> performAdministratorOperation(
                operation, session, entry, userId, authorities("ROLE_QUEUE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);
        verifyNoAdminOperationWrites();
    }

    @ParameterizedTest
    @EnumSource(AdminOperation.class)
    void shouldDenyQueueAdminWhenParentBusinessAssignmentIsRevoked(
            AdminOperation operation
    ) {
        assertQueueAdminAssignmentRevocationDenies(operation);
    }

    @ParameterizedTest
    @EnumSource(AdminOperation.class)
    void shouldDenyQueueAdminWhenChildQueueAssignmentIsRevoked(
            AdminOperation operation
    ) {
        assertQueueAdminAssignmentRevocationDenies(operation);
    }

    @ParameterizedTest
    @EnumSource(AdminOperation.class)
    void shouldDenyBusinessCreatorWithoutAnActiveAdministratorAssignment(
            AdminOperation operation
    ) {
        QueueSession session = createSession(10, 1);
        UUID creatorId = session.getQueue().getBusiness().getCreatedByUserId();
        QueueEntry entry = prepareAdministratorOperation(operation, session);
        when(businessAdminAssignmentRepository.existsActiveAssignment(
                creatorId,
                session.getQueue().getBusiness().getId()
        )).thenReturn(false);

        assertThatThrownBy(() -> performAdministratorOperation(
                operation, session, entry, creatorId, authorities("ROLE_BUSINESS_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);
        verifyNoAdminOperationWrites();
    }

    @ParameterizedTest
    @EnumSource(AdminOperation.class)
    void shouldDenyPlatformAdminWithoutAdministratorRole(
            AdminOperation operation
    ) {
        UUID userId = UUID.randomUUID();
        QueueSession session = createSession(10, 1);
        QueueEntry entry = prepareAdministratorOperation(operation, session);

        assertThatThrownBy(() -> performAdministratorOperation(
                operation, session, entry, userId, authorities("ROLE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);
        verifyNoInteractions(
                businessAdminAssignmentRepository,
                queueAdminAssignmentRepository
        );
        verifyNoAdminOperationWrites();
    }

    @ParameterizedTest
    @EnumSource(AdminOperation.class)
    void shouldPreferBusinessAdminAssignmentForDualRoleUser(
            AdminOperation operation
    ) {
        UUID userId = UUID.randomUUID();
        QueueSession session = createSession(10, 1);
        QueueEntry entry = prepareAdministratorOperation(operation, session);

        assertThat(performAdministratorOperation(
                operation,
                session,
                entry,
                userId,
                authorities("ROLE_BUSINESS_ADMIN", "ROLE_QUEUE_ADMIN")
        )).isNotNull();

        verify(businessAdminAssignmentRepository).existsActiveAssignment(
                userId,
                session.getQueue().getBusiness().getId()
        );
        verifyNoInteractions(queueAdminAssignmentRepository);
    }

    @Test
    void shouldRejectRecallingWhenAnyIdIsMissing() {
        UUID sessionId = UUID.randomUUID();
        UUID entryId = UUID.randomUUID();
        UUID administratorUserId = UUID.randomUUID();

        assertThatThrownBy(() -> recallEntry(
                null, entryId, administratorUserId
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("session ID");
        assertThatThrownBy(() -> recallEntry(
                sessionId, null, administratorUserId
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("entry ID");
        assertThatThrownBy(() -> recallEntry(
                sessionId, entryId, null
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("acting user ID");

        verifyNoInteractions(
                queueSessionRepository,
                queueEntryRepository,
                queueOperationRepository,
                outboxEventRepository
        );
    }

    @Test
    void shouldRejectRecallingWhenSessionIsMissing() {
        UUID sessionId = UUID.randomUUID();
        when(queueSessionRepository.findByIdForUpdate(sessionId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> recallEntry(
                sessionId, UUID.randomUUID(), UUID.randomUUID()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue session not found");

        verifyNoCallWrites();
        verifyNoInteractions(queueEntryRepository);
    }

    @Test
    void shouldRejectRecallingWhenSessionIsNotOpen() {
        for (QueueSessionStatus status : List.of(
                QueueSessionStatus.PAUSED,
                QueueSessionStatus.CLOSED,
                QueueSessionStatus.CANCELLED
        )) {
            QueueSession session = createSession(10, 1);
            session.setStatus(status);
            when(queueSessionRepository.findByIdForUpdate(session.getId()))
                    .thenReturn(Optional.of(session));

            assertThatThrownBy(() -> recallEntry(
                    session.getId(), UUID.randomUUID(), UUID.randomUUID()
            )).isInstanceOf(QueueValidationException.class)
                    .hasMessageContaining(status.name());
        }

        verifyNoCallWrites();
        verifyNoInteractions(queueEntryRepository);
    }

    @Test
    void shouldRejectRecallingEntryNotFoundInSession() {
        QueueSession session = createSession(10, 1);
        UUID entryId = UUID.randomUUID();
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findByIdAndSessionId(entryId, session.getId()))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> recallEntry(
                session.getId(), entryId, UUID.randomUUID()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue entry not found in session");

        verifyNoCallWrites();
    }

    @Test
    void shouldRejectRecallingEntryUnlessItsStatusIsSkipped() {
        for (QueueEntryStatus status : List.of(
                QueueEntryStatus.WAITING,
                QueueEntryStatus.CALLED,
                QueueEntryStatus.COMPLETED,
                QueueEntryStatus.LEFT,
                QueueEntryStatus.CANCELLED
        )) {
            QueueSession session = createSession(10, 1);
            QueueEntry entry = createQueueEntry(session, 5, status);
            when(queueSessionRepository.findByIdForUpdate(session.getId()))
                    .thenReturn(Optional.of(session));
            doReturn(Optional.of(entry)).when(queueEntryRepository)
                    .findByIdAndSessionId(entry.getId(), session.getId());

            assertThatThrownBy(() -> recallEntry(
                    session.getId(), entry.getId(), UUID.randomUUID()
            )).isInstanceOf(QueueValidationException.class)
                    .hasMessageContaining(status.name());
        }

        verifyNoCallWrites();
    }

    @Test
    void shouldRejectRecallingWhenAnotherEntryIsAlreadyCalled() {
        QueueSession session = createSession(10, 1);
        QueueEntry skippedEntry = createQueueEntry(session, 5, QueueEntryStatus.SKIPPED);
        QueueEntry calledEntry = createQueueEntry(session, 4, QueueEntryStatus.CALLED);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findByIdAndSessionId(skippedEntry.getId(), session.getId()))
                .thenReturn(Optional.of(skippedEntry));
        when(queueEntryRepository.findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                session.getId(), QueueEntryStatus.CALLED
        )).thenReturn(Optional.of(calledEntry));

        assertThatThrownBy(() -> recallEntry(
                session.getId(), skippedEntry.getId(), UUID.randomUUID()
        )).isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("already being called");

        verifyNoCallWrites();
    }

    @Test
    void shouldReturnSessionSummaryWithAvailableSpacesAndNextTicketDetails() {
        QueueSession session = createSession(10, 21);
        session.setSessionDate(LocalDate.of(2031, 3, 10));
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
        when(queueEntryRepository.countBySessionIdAndStatusIn(session.getId(), ACTIVE_STATUSES))
                .thenReturn(4L);

        QueueSessionSummaryResponse summary = queueEntryService.getSessionSummary(session.getId());

        assertThat(summary.sessionId()).isEqualTo(session.getId());
        assertThat(summary.status()).isEqualTo(QueueSessionStatus.OPEN);
        assertThat(summary.sessionDate()).isEqualTo(session.getSessionDate());
        assertThat(summary.scheduledStartAt()).isEqualTo(session.getScheduledStartAt());
        assertThat(summary.capacity()).isEqualTo(10);
        assertThat(summary.activeTicketCount()).isEqualTo(4);
        assertThat(summary.availableSpaces()).isEqualTo(6);
        assertThat(summary.isFull()).isFalse();
        assertThat(summary.nextTicketNumber()).isEqualTo(21);
        assertThat(summary.nextTicketCode()).isEqualTo("Q021");
        verify(queueEntryRepository).countBySessionIdAndStatusIn(session.getId(), ACTIVE_STATUSES);
        verifyNoCallWrites();
        verify(queueSessionRepository, never()).save(any(QueueSession.class));

        assertThat(QueueSessionSummaryResponse.class.getRecordComponents())
                .extracting(java.lang.reflect.RecordComponent::getName)
                .doesNotContain("customerUserId", "customerName", "ticketDetails", "entries");
    }

    @Test
    void shouldReturnFullSessionSummaryWithoutNegativeAvailableSpaces() {
        QueueSession session = createSession(3, 9);
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
        when(queueEntryRepository.countBySessionIdAndStatusIn(session.getId(), ACTIVE_STATUSES))
                .thenReturn(5L);

        QueueSessionSummaryResponse summary = queueEntryService.getSessionSummary(session.getId());

        assertThat(summary.activeTicketCount()).isEqualTo(5);
        assertThat(summary.availableSpaces()).isZero();
        assertThat(summary.isFull()).isTrue();
        verifyNoCallWrites();
        verify(queueSessionRepository, never()).save(any(QueueSession.class));
    }

    @Test
    void shouldCountOnlyWaitingAndCalledEntriesInSessionSummary() {
        QueueSession session = createSession(10, 6);
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
        when(queueEntryRepository.countBySessionIdAndStatusIn(session.getId(), ACTIVE_STATUSES))
                .thenReturn(2L);

        QueueSessionSummaryResponse summary = queueEntryService.getSessionSummary(session.getId());

        assertThat(summary.activeTicketCount()).isEqualTo(2);
        verify(queueEntryRepository).countBySessionIdAndStatusIn(session.getId(), ACTIVE_STATUSES);
        verifyNoCallWrites();
    }

    @Test
    void shouldReturnSessionSummaryForEverySessionStatus() {
        for (QueueSessionStatus status : List.of(
                QueueSessionStatus.OPEN,
                QueueSessionStatus.PAUSED,
                QueueSessionStatus.CLOSED,
                QueueSessionStatus.CANCELLED
        )) {
            QueueSession session = createSession(10, 3);
            session.setStatus(status);
            when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
            when(queueEntryRepository.countBySessionIdAndStatusIn(
                    session.getId(), ACTIVE_STATUSES
            )).thenReturn(0L);

            QueueSessionSummaryResponse summary = queueEntryService.getSessionSummary(session.getId());

            assertThat(summary.status()).isEqualTo(status);
        }

        verifyNoCallWrites();
        verify(queueSessionRepository, never()).save(any(QueueSession.class));
    }

    @Test
    void shouldRejectSessionSummaryWhenSessionDoesNotExist() {
        UUID sessionId = UUID.randomUUID();
        when(queueSessionRepository.findById(sessionId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> queueEntryService.getSessionSummary(sessionId))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue session not found");

        verifyNoInteractions(queueEntryRepository);
        verifyNoCallWrites();
    }

    @Test
    void shouldRejectSessionSummaryWhenSessionIdIsNull() {
        assertThatThrownBy(() -> queueEntryService.getSessionSummary(null))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("session ID");

        verifyNoInteractions(
                queueSessionRepository,
                queueEntryRepository,
                queueOperationRepository,
                outboxEventRepository
        );
    }

    @Test
    void shouldAllowAnonymousUserToViewPublicBusinessSessionSummary() {
        QueueSession session = createSession(10, 4);
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
        when(queueEntryRepository.countBySessionIdAndStatusIn(session.getId(), ACTIVE_STATUSES))
                .thenReturn(2L);

        QueueSessionSummaryResponse summary = queueEntryService
                .getSessionSummaryVisibleToUser(session.getId(), null);

        assertThat(summary.sessionId()).isEqualTo(session.getId());
        assertThat(summary.activeTicketCount()).isEqualTo(2);
        verifyNoCallWrites();
    }

    @Test
    void shouldAllowAuthenticatedCustomerToViewPublicBusinessSessionSummary() {
        QueueSession session = createSession(10, 4);
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
        when(queueEntryRepository.countBySessionIdAndStatusIn(session.getId(), ACTIVE_STATUSES))
                .thenReturn(1L);

        QueueSessionSummaryResponse summary = queueEntryService
                .getSessionSummaryVisibleToUser(session.getId(), UUID.randomUUID());

        assertThat(summary.sessionId()).isEqualTo(session.getId());
        assertThat(summary.activeTicketCount()).isEqualTo(1);
        verifyNoCallWrites();
    }

    @Test
    void shouldHidePrivateBusinessSessionSummaryFromItsCreator() {
        QueueSession session = createSession(10, 4);
        session.getQueue().getBusiness().setPublic(false);
        UUID ownerId = session.getQueue().getBusiness().getCreatedByUserId();
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));

        assertThatThrownBy(() -> queueEntryService
                .getSessionSummaryVisibleToUser(session.getId(), ownerId))
                .isInstanceOf(QueueValidationException.class)
                .hasMessage("Queue session not found: " + session.getId())
                .hasFieldOrPropertyWithValue("category", QueueValidationCategory.NOT_FOUND);

        verifyNoInteractions(queueEntryRepository);
        verifyNoCallWrites();
    }

    @Test
    void shouldHidePrivateBusinessSessionSummaryFromAnonymousUser() {
        QueueSession session = createSession(10, 4);
        session.getQueue().getBusiness().setPublic(false);
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));

        assertThatThrownBy(() -> queueEntryService
                .getSessionSummaryVisibleToUser(session.getId(), null))
                .isInstanceOf(QueueValidationException.class)
                .hasMessage("Queue session not found: " + session.getId())
                .hasFieldOrPropertyWithValue("category", QueueValidationCategory.NOT_FOUND);

        verifyNoInteractions(queueEntryRepository);
        verifyNoCallWrites();
    }

    @Test
    void shouldHidePrivateBusinessSessionSummaryFromOtherAuthenticatedUser() {
        QueueSession session = createSession(10, 4);
        session.getQueue().getBusiness().setPublic(false);
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));

        assertThatThrownBy(() -> queueEntryService
                .getSessionSummaryVisibleToUser(session.getId(), UUID.randomUUID()))
                .isInstanceOf(QueueValidationException.class)
                .hasMessage("Queue session not found: " + session.getId())
                .hasFieldOrPropertyWithValue("category", QueueValidationCategory.NOT_FOUND);

        verifyNoInteractions(queueEntryRepository);
        verifyNoCallWrites();
    }

    @Test
    void shouldReturnNotFoundWhenVisibleSessionSummarySessionDoesNotExist() {
        UUID sessionId = UUID.randomUUID();
        when(queueSessionRepository.findById(sessionId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> queueEntryService
                .getSessionSummaryVisibleToUser(sessionId, null))
                .isInstanceOf(QueueValidationException.class)
                .hasMessage("Queue session not found: " + sessionId)
                .hasFieldOrPropertyWithValue("category", QueueValidationCategory.NOT_FOUND);

        verifyNoInteractions(queueEntryRepository);
        verifyNoCallWrites();
    }

    @Test
    void shouldReturnOnlyCustomersEntriesInTicketNumberOrder() {
        UUID customerUserId = UUID.randomUUID();
        authenticateAs(customerUserId);
        QueueSession session = createSession(10, 5);
        QueueEntry firstEntry = createQueueEntry(session, 2, QueueEntryStatus.WAITING);
        firstEntry.setCustomerUserId(customerUserId);
        firstEntry.setJoinedAt(CALL_TIME.minusSeconds(120));
        QueueEntry secondEntry = createQueueEntry(session, 4, QueueEntryStatus.CALLED);
        secondEntry.setCustomerUserId(customerUserId);
        secondEntry.setJoinedAt(CALL_TIME.minusSeconds(60));
        secondEntry.setCalledAt(CALL_TIME);
        QueueEntry otherCustomerEntry = createQueueEntry(session, 3, QueueEntryStatus.WAITING);
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
        when(queueEntryRepository.findBySessionIdAndCustomerUserIdOrderByTicketNumberAsc(
                session.getId(), customerUserId
        )).thenReturn(List.of(firstEntry, secondEntry));

        List<MyQueueEntryResponse> entries = queueEntryService.getMyQueueEntries(session.getId());

        assertThat(entries).hasSize(2);
        assertThat(entries).extracting(MyQueueEntryResponse::ticketNumber).containsExactly(2, 4);
        assertThat(entries).extracting(MyQueueEntryResponse::entryId)
                .containsExactly(firstEntry.getId(), secondEntry.getId())
                .doesNotContain(otherCustomerEntry.getId());
        assertThat(entries.getFirst().ticketCode()).isEqualTo("Q002");
        assertThat(entries.getFirst().status()).isEqualTo(QueueEntryStatus.WAITING);
        assertThat(entries.getFirst().joinedAt()).isEqualTo(firstEntry.getJoinedAt());
        assertThat(entries.get(0).calledAt()).isNull();
        assertThat(entries.get(0).completedAt()).isNull();
        assertThat(entries.get(1).status()).isEqualTo(QueueEntryStatus.CALLED);
        assertThat(entries.get(1).calledAt()).isEqualTo(CALL_TIME);
        verify(queueEntryRepository).findBySessionIdAndCustomerUserIdOrderByTicketNumberAsc(
                session.getId(), customerUserId
        );
        verify(queueEntryRepository, never()).findBySessionIdOrderByTicketNumberAsc(
                session.getId()
        );
        verifyNoCallWrites();
        verify(queueSessionRepository, never()).save(any(QueueSession.class));

        assertThat(MyQueueEntryResponse.class.getRecordComponents())
                .extracting(java.lang.reflect.RecordComponent::getName)
                .doesNotContain("customerUserId", "customerName", "businessOwnerUserId");
    }

    @Test
    void shouldReturnEntriesWithEverySupportedStatus() {
        UUID customerUserId = UUID.randomUUID();
        authenticateAs(customerUserId);
        QueueSession session = createSession(10, 7);
        List<QueueEntryStatus> statuses = List.of(
                QueueEntryStatus.WAITING,
                QueueEntryStatus.CALLED,
                QueueEntryStatus.COMPLETED,
                QueueEntryStatus.SKIPPED,
                QueueEntryStatus.LEFT,
                QueueEntryStatus.CANCELLED
        );
        List<QueueEntry> entries = statuses.stream()
                .map(status -> {
                    QueueEntry entry = createQueueEntry(session, statuses.indexOf(status) + 1, status);
                    entry.setCustomerUserId(customerUserId);
                    return entry;
                })
                .toList();
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
        when(queueEntryRepository.findBySessionIdAndCustomerUserIdOrderByTicketNumberAsc(
                session.getId(), customerUserId
        )).thenReturn(entries);

        List<MyQueueEntryResponse> results = queueEntryService.getMyQueueEntries(session.getId());

        assertThat(results).extracting(MyQueueEntryResponse::status).containsExactlyElementsOf(statuses);
        verifyNoCallWrites();
    }

    @Test
    void shouldReturnEmptyListWhenCustomerHasNoEntries() {
        UUID customerUserId = UUID.randomUUID();
        authenticateAs(customerUserId);
        QueueSession session = createSession(10, 1);
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
        when(queueEntryRepository.findBySessionIdAndCustomerUserIdOrderByTicketNumberAsc(
                session.getId(), customerUserId
        )).thenReturn(List.of());

        assertThat(queueEntryService.getMyQueueEntries(session.getId())).isEmpty();
        verify(queueEntryRepository).findBySessionIdAndCustomerUserIdOrderByTicketNumberAsc(
                session.getId(), customerUserId
        );
        verifyNoCallWrites();
    }

    @Test
    void shouldRejectMyQueueEntriesWhenSessionIdIsNull() {
        assertThatThrownBy(() -> queueEntryService.getMyQueueEntries(null))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("session ID");

        verifyNoInteractions(
                queueSessionRepository,
                queueEntryRepository,
                queueOperationRepository,
                outboxEventRepository
        );
    }

    @Test
    void shouldRejectMyQueueEntriesWhenAuthenticationIsMissingBeforeDatabaseAccess() {
        assertThatThrownBy(() -> queueEntryService.getMyQueueEntries(UUID.randomUUID()))
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        verifyNoInteractions(
                queueSessionRepository,
                queueEntryRepository,
                queueOperationRepository,
                outboxEventRepository
        );
    }

    @Test
    void shouldRejectMyQueueEntriesWhenSessionDoesNotExist() {
        UUID sessionId = UUID.randomUUID();
        authenticateAs(UUID.randomUUID());
        when(queueSessionRepository.findById(sessionId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> queueEntryService.getMyQueueEntries(sessionId))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue session not found");

        verifyNoInteractions(queueEntryRepository);
        verifyNoCallWrites();
    }

    @Test
    void shouldReturnAllSessionEntriesInTicketNumberOrderWithCustomerIds() {
        QueueSession session = createSession(10, 7);
        QueueEntry firstEntry = createQueueEntry(session, 2, QueueEntryStatus.WAITING);
        firstEntry.setJoinedAt(CALL_TIME.minusSeconds(120));
        QueueEntry secondEntry = createQueueEntry(session, 5, QueueEntryStatus.CALLED);
        secondEntry.setCalledAt(CALL_TIME);
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
        when(queueEntryRepository.findBySessionIdOrderByTicketNumberAsc(session.getId()))
                .thenReturn(List.of(firstEntry, secondEntry));

        List<SessionQueueEntryResponse> entries = queueEntryService.getSessionEntries(session.getId());

        assertThat(entries).hasSize(2);
        assertThat(entries).extracting(SessionQueueEntryResponse::ticketNumber)
                .containsExactly(2, 5);
        assertThat(entries).extracting(SessionQueueEntryResponse::entryId)
                .containsExactly(firstEntry.getId(), secondEntry.getId());
        assertThat(entries).extracting(SessionQueueEntryResponse::customerUserId)
                .containsExactly(firstEntry.getCustomerUserId(), secondEntry.getCustomerUserId());
        assertThat(entries.getFirst().ticketCode()).isEqualTo("Q002");
        assertThat(entries.get(0).status()).isEqualTo(QueueEntryStatus.WAITING);
        assertThat(entries.get(0).joinedAt()).isEqualTo(firstEntry.getJoinedAt());
        assertThat(entries.get(1).status()).isEqualTo(QueueEntryStatus.CALLED);
        assertThat(entries.get(1).calledAt()).isEqualTo(CALL_TIME);
        assertThat(entries.get(1).completedAt()).isNull();
        verify(queueEntryRepository).findBySessionIdOrderByTicketNumberAsc(session.getId());
        verify(queueEntryRepository, never())
                .findBySessionIdAndCustomerUserIdOrderByTicketNumberAsc(any(), any());
        verifyNoCallWrites();
        verify(queueSessionRepository, never()).save(any(QueueSession.class));
    }

    @Test
    void shouldIncludeEverySupportedStatusInSessionEntries() {
        QueueSession session = createSession(10, 7);
        List<QueueEntryStatus> statuses = List.of(
                QueueEntryStatus.WAITING,
                QueueEntryStatus.CALLED,
                QueueEntryStatus.COMPLETED,
                QueueEntryStatus.SKIPPED,
                QueueEntryStatus.LEFT,
                QueueEntryStatus.CANCELLED
        );
        List<QueueEntry> entries = statuses.stream()
                .map(status -> createQueueEntry(session, statuses.indexOf(status) + 1, status))
                .toList();
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
        when(queueEntryRepository.findBySessionIdOrderByTicketNumberAsc(session.getId()))
                .thenReturn(entries);

        List<SessionQueueEntryResponse> results = queueEntryService.getSessionEntries(session.getId());

        assertThat(results).extracting(SessionQueueEntryResponse::status)
                .containsExactlyElementsOf(statuses);
        verifyNoCallWrites();
    }

    @Test
    void shouldReturnEmptyListWhenSessionHasNoEntries() {
        QueueSession session = createSession(10, 1);
        when(queueSessionRepository.findById(session.getId())).thenReturn(Optional.of(session));
        when(queueEntryRepository.findBySessionIdOrderByTicketNumberAsc(session.getId()))
                .thenReturn(List.of());

        assertThat(queueEntryService.getSessionEntries(session.getId())).isEmpty();
        verify(queueEntryRepository).findBySessionIdOrderByTicketNumberAsc(session.getId());
        verifyNoCallWrites();
    }

    @Test
    void shouldRejectSessionEntriesWhenSessionIdIsNull() {
        assertThatThrownBy(() -> queueEntryService.getSessionEntries(null))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("session ID");

        verifyNoInteractions(
                queueSessionRepository,
                queueEntryRepository,
                queueOperationRepository,
                outboxEventRepository
        );
    }

    @Test
    void shouldRejectSessionEntriesWhenSessionDoesNotExist() {
        UUID sessionId = UUID.randomUUID();
        when(queueSessionRepository.findById(sessionId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> queueEntryService.getSessionEntries(sessionId))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue session not found");

        verifyNoInteractions(queueEntryRepository);
        verifyNoCallWrites();
    }

    private QueueEntry prepareAdministratorOperation(
            AdminOperation operation,
            QueueSession session
    ) {
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        QueueEntryStatus status = switch (operation) {
            case CALL_NEXT -> QueueEntryStatus.WAITING;
            case COMPLETE, SKIP -> QueueEntryStatus.CALLED;
            case RECALL -> QueueEntryStatus.SKIPPED;
        };
        QueueEntry entry = createQueueEntry(session, 1, status);
        if (operation == AdminOperation.CALL_NEXT) {
            lenient().when(queueEntryRepository
                    .findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                            session.getId(), QueueEntryStatus.CALLED
                    )).thenReturn(Optional.empty());
            lenient().when(queueEntryRepository
                    .findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                            session.getId(), QueueEntryStatus.WAITING
                    )).thenReturn(Optional.of(entry));
        } else {
            lenient().when(queueEntryRepository.findByIdAndSessionId(
                    entry.getId(), session.getId()
            )).thenReturn(Optional.of(entry));
            if (operation == AdminOperation.RECALL) {
                lenient().when(queueEntryRepository
                        .findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                                session.getId(), QueueEntryStatus.CALLED
                        )).thenReturn(Optional.empty());
            }
        }
        return entry;
    }

    private QueueEntry performAdministratorOperation(
            AdminOperation operation,
            QueueSession session,
            QueueEntry entry,
            UUID userId,
            Collection<GrantedAuthority> authorities
    ) {
        return switch (operation) {
            case CALL_NEXT -> queueEntryService.callNext(
                    session.getId(), userId, authorities
            );
            case COMPLETE -> queueEntryService.completeEntry(
                    session.getId(), entry.getId(), userId, authorities
            );
            case SKIP -> queueEntryService.skipEntry(
                    session.getId(), entry.getId(), userId, authorities
            );
            case RECALL -> queueEntryService.recallEntry(
                    session.getId(), entry.getId(), userId, authorities
            );
        };
    }

    private void assertQueueAdminAssignmentRevocationDenies(AdminOperation operation) {
        UUID userId = UUID.randomUUID();
        QueueSession session = createSession(10, 1);
        QueueEntry entry = prepareAdministratorOperation(operation, session);
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                userId,
                session.getQueue().getBusiness().getId(),
                session.getQueue().getId()
        )).thenReturn(false);

        assertThatThrownBy(() -> performAdministratorOperation(
                operation, session, entry, userId, authorities("ROLE_QUEUE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);
        verifyNoAdminOperationWrites();
    }

    private Collection<GrantedAuthority> authorities(String... roles) {
        return java.util.Arrays.stream(roles)
                .map(SimpleGrantedAuthority::new)
                .map(authority -> (GrantedAuthority) authority)
                .toList();
    }

    private AdministratorAuthorizationService createAuthorizationService() {
        return new AdministratorAuthorizationService(
                businessAdminAssignmentRepository,
                queueAdminAssignmentRepository
        );
    }

    private QueueEntry callNext(UUID sessionId, UUID actingUserId) {
        return queueEntryService.callNext(
                sessionId, actingUserId, authorities("ROLE_BUSINESS_ADMIN")
        );
    }

    private QueueEntry completeEntry(UUID sessionId, UUID entryId, UUID actingUserId) {
        return queueEntryService.completeEntry(
                sessionId, entryId, actingUserId, authorities("ROLE_BUSINESS_ADMIN")
        );
    }

    private QueueEntry skipEntry(UUID sessionId, UUID entryId, UUID actingUserId) {
        return queueEntryService.skipEntry(
                sessionId, entryId, actingUserId, authorities("ROLE_BUSINESS_ADMIN")
        );
    }

    private QueueEntry recallEntry(UUID sessionId, UUID entryId, UUID actingUserId) {
        return queueEntryService.recallEntry(
                sessionId, entryId, actingUserId, authorities("ROLE_BUSINESS_ADMIN")
        );
    }

    private void verifyNoAdminOperationWrites() {
        verify(queueEntryRepository, never()).save(any(QueueEntry.class));
        verify(queueOperationRepository, never()).save(any(QueueOperation.class));
        verify(outboxEventRepository, never()).save(any(OutboxEvent.class));
    }

    private enum AdminOperation {
        CALL_NEXT,
        COMPLETE,
        SKIP,
        RECALL
    }

    private void stubJoinChecks(QueueSession session, UUID customerUserId, long activeCount) {
        authenticateAs(customerUserId);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        stubCustomerHasNoActiveEntry(session, customerUserId);
        when(queueEntryRepository.countBySessionIdAndStatusIn(
                session.getId(), ACTIVE_STATUSES
        )).thenReturn(activeCount);
    }

    private void stubCallNext(QueueSession session, Optional<QueueEntry> waitingEntry) {
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository.findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                session.getId(), QueueEntryStatus.CALLED
        )).thenReturn(Optional.empty());
        when(queueEntryRepository.findFirstBySessionIdAndStatusOrderByTicketNumberAsc(
                session.getId(), QueueEntryStatus.WAITING
        )).thenReturn(waitingEntry);
    }

    private void stubCustomerHasNoActiveEntry(QueueSession session, UUID customerUserId) {
        authenticateAs(customerUserId);
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository
                .findFirstBySessionIdAndCustomerUserIdAndStatusInOrderByTicketNumberAsc(
                        session.getId(), customerUserId, ACTIVE_STATUSES
                ))
                .thenReturn(Optional.empty());
    }

    private void authenticateAs(UUID customerUserId) {
        authenticatedCustomerId = customerUserId;
    }

    private QueueSession createSession(int capacity, int nextTicketNumber) {
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setId(UUID.randomUUID());
        business.setCreatedByUserId(UUID.randomUUID());
        business.setName("Test Business");

        Queue queue = BeanUtils.instantiateClass(Queue.class);
        queue.setId(UUID.randomUUID());
        queue.setBusiness(business);
        queue.setName("General");

        QueueSession session = BeanUtils.instantiateClass(QueueSession.class);
        session.setId(UUID.randomUUID());
        session.setQueue(queue);
        session.setCapacity(capacity);
        session.setNextTicketNumber(nextTicketNumber);
        session.setStatus(QueueSessionStatus.OPEN);
        session.setScheduledStartAt(CALL_TIME);
        return session;
    }

    private QueueEntry createQueueEntry(
            QueueSession session,
            int ticketNumber,
            QueueEntryStatus status
    ) {
        QueueEntry entry = BeanUtils.instantiateClass(QueueEntry.class);
        entry.setId(UUID.randomUUID());
        entry.setSession(session);
        entry.setCustomerUserId(UUID.randomUUID());
        entry.setTicketNumber(ticketNumber);
        entry.setTicketCode(String.format("Q%03d", ticketNumber));
        entry.setStatus(status);
        return entry;
    }

    private QueueEntry createEntry(
            QueueSession session,
            UUID customerUserId,
            QueueEntryStatus status
    ) {
        QueueEntry entry = BeanUtils.instantiateClass(QueueEntry.class);
        entry.setId(UUID.randomUUID());
        entry.setSession(session);
        entry.setCustomerUserId(customerUserId);
        entry.setStatus(status);
        return entry;
    }

    private void verifyNoCreatedRecords() {
        verify(queueEntryRepository, never()).saveAndFlush(any(QueueEntry.class));
        verify(queueSessionRepository, never()).save(any(QueueSession.class));
        verify(queueOperationRepository, never()).save(any(QueueOperation.class));
        verify(outboxEventRepository, never()).save(any(OutboxEvent.class));
    }

    private void verifyNoCallWrites() {
        verify(queueEntryRepository, never()).save(any(QueueEntry.class));
        verify(queueOperationRepository, never()).save(any(QueueOperation.class));
        verify(outboxEventRepository, never()).save(any(OutboxEvent.class));
    }
}
