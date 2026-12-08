package com.lineless.queue_service.repository;

import com.lineless.queue_service.config.AbstractRepositoryTest;
import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.entity.QueueSession;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueueSessionRepositoryTest extends AbstractRepositoryTest {

    @Autowired
    private BusinessRepository businessRepository;

    @Autowired
    private QueueRepository queueRepository;

    @Autowired
    private QueueSessionRepository queueSessionRepository;

    @Test
    void shouldFindSessionsByQueueId() {

        Business business = createBusiness();
        Queue queue = createQueue(business);

        QueueSession firstSession = createSession(queue, LocalDate.now());
        QueueSession secondSession = createSession(
                queue,
                LocalDate.now().plusDays(1)
        );

        List<QueueSession> sessions =
                queueSessionRepository.findByQueueId(queue.getId());

        assertThat(sessions)
                .extracting(QueueSession::getId)
                .containsExactlyInAnyOrder(
                        firstSession.getId(),
                        secondSession.getId()
                );
    }

    @Test
    void shouldPersistMultipleSessionsForQueueAndDateWhenStartTimesDiffer() {
        Business business = createBusiness();
        Queue queue = createQueue(business);
        LocalDate date = LocalDate.now(ZoneId.of("Asia/Colombo"));

        QueueSession morning = createSession(queue, date, date.atTime(10, 0)
                .atZone(ZoneId.of("Asia/Colombo")).toInstant());
        QueueSession evening = createSession(queue, date, date.atTime(18, 0)
                .atZone(ZoneId.of("Asia/Colombo")).toInstant());

        assertThat(queueSessionRepository.findByQueueIdAndSessionDateBetweenOrderBySessionDateAsc(
                queue.getId(), date, date
        )).extracting(QueueSession::getId)
                .containsExactlyInAnyOrder(morning.getId(), evening.getId());
    }

    @Test
    void shouldEnforceUniqueQueueAndExactScheduledStartTime() {
        Business business = createBusiness();
        Queue queue = createQueue(business);
        LocalDate date = LocalDate.now(ZoneId.of("Asia/Colombo"));
        java.time.Instant start = date.atTime(10, 0).atZone(ZoneId.of("Asia/Colombo")).toInstant();
        createSession(queue, date, start);

        assertThatThrownBy(() -> createSession(queue, date, start))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    private Business createBusiness() {
        Business business = BeanUtils.instantiateClass(Business.class);

        business.setCreatedByUserId(UUID.randomUUID());
        business.setName("Test Business");
        business.setPublic(true);

        return businessRepository.saveAndFlush(business);
    }

    private Queue createQueue(Business business) {
        Queue queue = BeanUtils.instantiateClass(Queue.class);

        queue.setBusiness(business);
        queue.setName("General");
        queue.setAverageServiceTimeMinutes(10);
        queue.setMaxCapacity(50);

        return queueRepository.saveAndFlush(queue);
    }

    private QueueSession createSession(Queue queue, LocalDate sessionDate) {
        return createSession(queue, sessionDate, sessionDate.atStartOfDay(
                ZoneId.of("Asia/Colombo")).toInstant());
    }

    private QueueSession createSession(Queue queue, LocalDate sessionDate,
                                       java.time.Instant scheduledStartAt) {
        QueueSession session = BeanUtils.instantiateClass(QueueSession.class);

        session.setQueue(queue);
        session.setSessionDate(sessionDate);
        session.setStatus(
                com.lineless.queue_service.enums.QueueSessionStatus.OPEN
        );
        session.setCapacity(50);
        session.setScheduledStartAt(scheduledStartAt);
        session.setNextTicketNumber(1);

        return queueSessionRepository.saveAndFlush(session);
    }
}
