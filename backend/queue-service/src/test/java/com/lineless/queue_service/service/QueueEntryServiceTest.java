package com.lineless.queue_service.service;

import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.OutboxEvent;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.entity.QueueEntry;
import com.lineless.queue_service.entity.QueueOperation;
import com.lineless.queue_service.entity.QueueSession;
import com.lineless.queue_service.enums.QueueEntryStatus;
import com.lineless.queue_service.enums.QueueOperationType;
import com.lineless.queue_service.enums.QueueSessionStatus;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.repository.OutboxEventRepository;
import com.lineless.queue_service.repository.QueueEntryRepository;
import com.lineless.queue_service.repository.QueueOperationRepository;
import com.lineless.queue_service.repository.QueueSessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.BeanUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.doReturn;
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

    private QueueEntryService queueEntryService;

    @BeforeEach
    void setUp() {
        queueEntryService = new QueueEntryService(
                queueEntryRepository,
                queueSessionRepository,
                queueOperationRepository,
                outboxEventRepository
        );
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
    }

    @Test
    void shouldJoinOpenSessionWithFirstTicketAndAuditAndOutboxEvent() {
        UUID customerUserId = UUID.randomUUID();
        QueueSession session = createSession(10, 1);
        stubJoinChecks(session, customerUserId, 0);

        QueueEntry entry = queueEntryService.joinQueue(session.getId(), customerUserId);

        assertThat(entry.getSession()).isSameAs(session);
        assertThat(entry.getCustomerUserId()).isEqualTo(customerUserId);
        assertThat(entry.getTicketNumber()).isEqualTo(1);
        assertThat(entry.getTicketCode()).isEqualTo("Q001");
        assertThat(entry.getStatus()).isEqualTo(QueueEntryStatus.WAITING);
        assertThat(session.getNextTicketNumber()).isEqualTo(2);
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

        QueueEntry firstEntry = queueEntryService.joinQueue(session.getId(), firstCustomerId);
        QueueEntry secondEntry = queueEntryService.joinQueue(
                session.getId(),
                secondCustomerId
        );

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
        QueueSession session = createSession(1002, 1000);
        stubJoinChecks(session, customerUserId, 0);

        QueueEntry entry = queueEntryService.joinQueue(session.getId(), customerUserId);

        assertThat(entry.getTicketNumber()).isEqualTo(1000);
        assertThat(entry.getTicketCode()).isEqualTo("Q1000");
        assertThat(session.getNextTicketNumber()).isEqualTo(1001);
    }

    @Test
    void shouldRejectMissingSessionId() {
        assertThatThrownBy(() -> queueEntryService.joinQueue(null, UUID.randomUUID()))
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
    void shouldRejectMissingCustomerId() {
        assertThatThrownBy(() -> queueEntryService.joinQueue(UUID.randomUUID(), null))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("customer user ID");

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
        when(queueSessionRepository.findByIdForUpdate(sessionId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> queueEntryService.joinQueue(sessionId, UUID.randomUUID()))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Queue session not found");

        verifyNoCreatedRecords();
    }

    @Test
    void shouldRejectJoiningNonOpenSessions() {
        UUID customerUserId = UUID.randomUUID();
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
                    session.getId(), customerUserId
            )).isInstanceOf(QueueValidationException.class)
                    .hasMessageContaining(status.name());
        }

        verifyNoCreatedRecords();
        verifyNoInteractions(queueEntryRepository, queueOperationRepository, outboxEventRepository);
    }

    @Test
    void shouldRejectCustomerWithAnExistingActiveEntry() {
        UUID customerUserId = UUID.randomUUID();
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
                    session.getId(), customerUserId
            )).isInstanceOf(QueueValidationException.class)
                    .hasMessageContaining("already has an active entry");
        }

        verify(queueEntryRepository, never()).countBySessionIdAndStatusIn(any(), any());
        verifyNoCreatedRecords();
    }

    @Test
    void shouldAllowCustomerToRejoinAfterPreviousEntryIsNoLongerActive() {
        UUID customerUserId = UUID.randomUUID();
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

            QueueEntry entry = queueEntryService.joinQueue(session.getId(), customerUserId);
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
        QueueSession session = createSession(2, 3);
        stubCustomerHasNoActiveEntry(session, customerUserId);
        when(queueEntryRepository.countBySessionIdAndStatusIn(
                session.getId(), ACTIVE_STATUSES
        )).thenReturn(2L);

        assertThatThrownBy(() -> queueEntryService.joinQueue(session.getId(), customerUserId))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("capacity");

        verifyNoCreatedRecords();
    }

    @Test
    void shouldJoinWhenCapacityIsAvailable() {
        UUID customerUserId = UUID.randomUUID();
        QueueSession session = createSession(3, 4);
        stubJoinChecks(session, customerUserId, 2);

        QueueEntry entry = queueEntryService.joinQueue(session.getId(), customerUserId);

        assertThat(entry.getTicketNumber()).isEqualTo(4);
        assertThat(session.getNextTicketNumber()).isEqualTo(5);
        verify(queueEntryRepository).countBySessionIdAndStatusIn(
                session.getId(), ACTIVE_STATUSES
        );
        verify(queueEntryRepository).saveAndFlush(entry);
    }

    private void stubJoinChecks(QueueSession session, UUID customerUserId, long activeCount) {
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        stubCustomerHasNoActiveEntry(session, customerUserId);
        when(queueEntryRepository.countBySessionIdAndStatusIn(
                session.getId(), ACTIVE_STATUSES
        )).thenReturn(activeCount);
    }

    private void stubCustomerHasNoActiveEntry(QueueSession session, UUID customerUserId) {
        when(queueSessionRepository.findByIdForUpdate(session.getId()))
                .thenReturn(Optional.of(session));
        when(queueEntryRepository
                .findFirstBySessionIdAndCustomerUserIdAndStatusInOrderByTicketNumberAsc(
                        session.getId(), customerUserId, ACTIVE_STATUSES
                ))
                .thenReturn(Optional.empty());
    }

    private QueueSession createSession(int capacity, int nextTicketNumber) {
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setId(UUID.randomUUID());
        business.setOwnerUserId(UUID.randomUUID());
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
        return session;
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
}
