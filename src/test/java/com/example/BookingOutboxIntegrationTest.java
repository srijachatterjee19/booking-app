package com.example;

import com.example.booking_api.BookingApiApplication;
import com.example.booking_api.availability.event.AvailabilityChangedEvent;
import com.example.dto.BookingEventPayload;
import com.example.dto.BookingResponse;
import com.example.dto.CreateBookingRequest;
import com.example.entities.Booking;
import com.example.entities.Property;
import com.example.entities.User;
import com.example.enums.BookingStatus;
import com.example.exceptions.InvalidBookingStateException;
import com.example.exceptions.PropertyUnavailableException;
import com.example.repository.BookingRepository;
import com.example.repository.BookingSpecifications;
import com.example.repository.OutboxEventRepository;
import com.example.repository.PropertyRepository;
import com.example.repository.UserRepository;
import com.example.service.BookingService;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;

// Not @Transactional: each service call must commit or roll back for real, so
// the test can check what is actually durable afterwards.
@SpringBootTest(classes = BookingApiApplication.class)
@Import(BookingOutboxIntegrationTest.FailureInjectionConfig.class)
@ActiveProfiles("test")
class BookingOutboxIntegrationTest {

        private static final Logger log = LoggerFactory.getLogger(BookingOutboxIntegrationTest.class);

        private static final LocalDate CHECK_IN = LocalDate.of(2027, 3, 10);
        private static final LocalDate CHECK_OUT = LocalDate.of(2027, 3, 15);

        @Autowired
        private BookingService bookingService;

        // Spies forward to the real repositories unless a test stubs them.
        // They are reset after each test.
        @MockitoSpyBean
        private BookingRepository bookingRepository;

        @MockitoSpyBean
        private OutboxEventRepository outboxEventRepository;

        @Autowired
        private UserRepository userRepository;

        @Autowired
        private PropertyRepository propertyRepository;

        @Autowired
        private JdbcTemplate jdbcTemplate;

        @Autowired
        private ObjectMapper objectMapper;

        @Autowired
        private FailOnceAfterOutboxWrite failOnce;

        private User user;
        private Property property;

        @BeforeEach
        void setUp() {
                user = new User();
                user.setName("Outbox Test User");
                user.setEmail("outbox-test-" + UUID.randomUUID() + "@example.com");
                user = userRepository.saveAndFlush(user);

                property = new Property();
                property.setName("Outbox Test Property");
                property.setLocation("London");
                property.setNightlyRate(new BigDecimal("120.00"));
                property = propertyRepository.saveAndFlush(property);
        }

        @AfterEach
        void cleanUp() {
                failOnce.disarm();
                runQuietly(() -> jdbcTemplate.update(
                                "DELETE FROM outbox_event WHERE payload->>'propertyId' = ?",
                                String.valueOf(property.getId())));
                runQuietly(() -> bookingRepository.deleteAll(bookingRepository.findAll(
                                BookingSpecifications.hasPropertyId(property.getId()))));
                runQuietly(() -> propertyRepository.deleteById(property.getId()));
                runQuietly(() -> userRepository.deleteById(user.getId()));
        }

        // ---- Committed changes have their event ----

        @Test
        void createBookingCommitsBookingCreatedEvent() {
                BookingResponse created = bookingService.createBooking(request(CHECK_IN, CHECK_OUT));

                List<StoredEvent> events = eventsForBooking(created.getId());
                assertEquals(1, events.size());

                StoredEvent event = events.get(0);
                assertEquals("Booking", event.aggregateType());
                assertEquals("BookingCreated", event.eventType());
                assertEquals(new BookingEventPayload(
                                1, created.getId(), user.getId(), property.getId(),
                                CHECK_IN, CHECK_OUT, BookingStatus.PENDING, 0L),
                                event.payload());
        }

        @Test
        void cancelBookingCommitsBookingCancelledEventWithIncrementedVersion() {
                Long id = bookingService.createBooking(request(CHECK_IN, CHECK_OUT)).getId();

                bookingService.cancelBooking(id);

                List<StoredEvent> events = eventsForBooking(id);
                assertEquals(List.of("BookingCreated", "BookingCancelled"), eventTypes(events));

                BookingEventPayload cancelled = events.get(1).payload();
                assertEquals(BookingStatus.CANCELLED, cancelled.status());
                // Matches the version committed on the booking row.
                assertEquals(bookingRepository.findById(id).orElseThrow().getVersion(),
                                cancelled.bookingVersion());
                assertEquals(1L, cancelled.bookingVersion());
        }

        // ---- Booking and event roll back together ----

        @Test
        void createBookingRollsBackBookingAndEventTogether() {
                failOnce.arm();

                assertThrows(SimulatedFailure.class,
                                () -> bookingService.createBooking(request(CHECK_IN, CHECK_OUT)));

                assertEquals(0, bookingCount(), "The booking insert should have rolled back");
                assertEquals(0, eventCount(), "The outbox insert should have rolled back");
        }

        @Test
        void createBookingRollsBackWhenOutboxWriteFails() {
                doThrow(new SimulatedFailure()).when(outboxEventRepository).save(any());

                assertThrows(SimulatedFailure.class,
                                () -> bookingService.createBooking(request(CHECK_IN, CHECK_OUT)));

                assertEquals(0, bookingCount(), "No booking should commit without its event");
                assertEquals(0, eventCount());
        }

        @Test
        void cancelBookingRollsBackStatusChangeAndEventTogether() {
                Long id = bookingService.createBooking(request(CHECK_IN, CHECK_OUT)).getId();
                failOnce.arm();

                assertThrows(SimulatedFailure.class, () -> bookingService.cancelBooking(id));

                Booking reloaded = bookingRepository.findById(id).orElseThrow();
                assertEquals(BookingStatus.PENDING, reloaded.getStatus());
                assertEquals(0L, reloaded.getVersion());
                assertEquals(List.of("BookingCreated"), eventTypes(eventsForBooking(id)));
        }

        // ---- Rejected operations write no event ----

        @Test
        void overlappingBookingIsRejectedWithoutEvent() {
                bookingService.createBooking(request(CHECK_IN, CHECK_OUT));

                assertThrows(PropertyUnavailableException.class,
                                () -> bookingService.createBooking(
                                                request(CHECK_IN.plusDays(2), CHECK_OUT.plusDays(2))));

                assertEquals(1, bookingCount());
                assertEquals(1, eventCount(), "Only the accepted booking should have an event");
        }

        @Test
        void cancellingAlreadyCancelledBookingWritesNoSecondEvent() {
                Long id = bookingService.createBooking(request(CHECK_IN, CHECK_OUT)).getId();
                bookingService.cancelBooking(id);

                assertThrows(InvalidBookingStateException.class, () -> bookingService.cancelBooking(id));

                assertEquals(List.of("BookingCreated", "BookingCancelled"), eventTypes(eventsForBooking(id)));
        }

        // ---- Conflicting operations: only the winner writes an event ----

        @Test
        void concurrentOverlappingBookingsWriteOneEventForTheWinner() throws Exception {
                ExecutorService executor = Executors.newFixedThreadPool(2);
                CountDownLatch ready = new CountDownLatch(2);
                CountDownLatch start = new CountDownLatch(1);

                List<Future<BookingResponse>> futures = new ArrayList<>();
                for (CreateBookingRequest request : List.of(
                                request(CHECK_IN, CHECK_OUT),
                                request(CHECK_IN.plusDays(2), CHECK_OUT.plusDays(2)))) {
                        futures.add(executor.submit(() -> {
                                ready.countDown();
                                start.await();
                                return bookingService.createBooking(request);
                        }));
                }

                List<BookingResponse> succeeded = new ArrayList<>();
                List<Throwable> failed = new ArrayList<>();
                try {
                        assertTrue(ready.await(5, TimeUnit.SECONDS), "Threads did not start in time");
                        start.countDown();
                        for (Future<BookingResponse> future : futures) {
                                try {
                                        succeeded.add(future.get(10, TimeUnit.SECONDS));
                                } catch (ExecutionException e) {
                                        failed.add(e.getCause());
                                }
                        }
                } finally {
                        shutDown(executor);
                }

                assertEquals(1, succeeded.size());
                assertEquals(1, failed.size());
                assertInstanceOf(PropertyUnavailableException.class, failed.get(0));

                assertEquals(1, eventCount());
                assertEquals(1, eventsForBooking(succeeded.get(0).getId()).size(),
                                "The single event should belong to the winning booking");
        }

        @Test
        void cancelLosingOptimisticLockConflictWritesNoEvent() throws Exception {
                Long id = bookingService.createBooking(request(CHECK_IN, CHECK_OUT)).getId();

                // The cancelling thread loads the booking at version 0, then waits
                // while the test thread confirms it (version 1).
                CountDownLatch loaded = new CountDownLatch(1);
                CountDownLatch resume = new CountDownLatch(1);
                pauseAfterLoad(id, loaded, resume);

                ExecutorService executor = Executors.newSingleThreadExecutor();
                try {
                        Future<BookingResponse> cancel = executor.submit(() -> {
                                PAUSED_THREAD.set(true);
                                try {
                                        return bookingService.cancelBooking(id);
                                } finally {
                                        PAUSED_THREAD.remove();
                                }
                        });
                        assertTrue(loaded.await(15, TimeUnit.SECONDS), "Cancel did not load the booking");

                        bookingService.confirmBooking(id);
                        resume.countDown();

                        ExecutionException failure = assertThrows(ExecutionException.class,
                                        () -> cancel.get(15, TimeUnit.SECONDS));
                        assertInstanceOf(OptimisticLockingFailureException.class, failure.getCause());
                } finally {
                        resume.countDown();
                        shutDown(executor);
                }

                assertEquals(BookingStatus.CONFIRMED,
                                bookingRepository.findById(id).orElseThrow().getStatus());
                assertEquals(List.of("BookingCreated"), eventTypes(eventsForBooking(id)),
                                "The rejected cancellation should have no event");
        }

        // ---- Failure injection ----

        private static final class SimulatedFailure extends RuntimeException {
                SimulatedFailure() {
                        super("Simulated failure inside the booking transaction");
                }
        }

        @TestConfiguration
        static class FailureInjectionConfig {
                @Bean
                FailOnceAfterOutboxWrite failOnceAfterOutboxWrite() {
                        return new FailOnceAfterOutboxWrite();
                }
        }

        /**
         * A plain @EventListener runs synchronously inside publishEvent(), which the
         * service calls after the outbox write has returned. Failing here is a later
         * step of the same booking transaction failing: the outbox row is only rolled
         * back if it was written in the booking's transaction, not one of its own.
         */
        static class FailOnceAfterOutboxWrite {

                @PersistenceContext
                private EntityManager entityManager;

                private final AtomicBoolean armed = new AtomicBoolean();

                void arm() {
                        armed.set(true);
                }

                void disarm() {
                        armed.set(false);
                }

                @EventListener
                void onAvailabilityChanged(AvailabilityChangedEvent event) {
                        if (armed.getAndSet(false)) {
                                // Send the booking and outbox rows to PostgreSQL first, so
                                // the rollback has real rows to undo.
                                entityManager.flush();
                                throw new SimulatedFailure();
                        }
                }
        }

        private static final ThreadLocal<Boolean> PAUSED_THREAD = ThreadLocal.withInitial(() -> false);

        // Pauses only the marked thread inside findById(bookingId), after the real
        // query has returned.
        private void pauseAfterLoad(Long bookingId, CountDownLatch loaded, CountDownLatch resume) {
                Answer<?> realRepository = mockingDetails(bookingRepository)
                                .getMockCreationSettings().getDefaultAnswer();
                doAnswer(invocation -> {
                        Object result = realRepository.answer(invocation);
                        if (PAUSED_THREAD.get() && bookingId.equals(invocation.getArgument(0))) {
                                loaded.countDown();
                                if (!resume.await(15, TimeUnit.SECONDS)) {
                                        throw new IllegalStateException("Paused thread was never resumed");
                                }
                        }
                        return result;
                }).when(bookingRepository).findById(any());
        }

        // ---- Helpers ----

        private record StoredEvent(String aggregateType, String eventType, BookingEventPayload payload) {
        }

        private CreateBookingRequest request(LocalDate checkIn, LocalDate checkOut) {
                return new CreateBookingRequest(user.getId(), property.getId(), checkIn, checkOut);
        }

        private List<StoredEvent> eventsForBooking(Long bookingId) {
                return jdbcTemplate.query("""
                                SELECT aggregate_type, event_type, payload::text AS payload
                                FROM outbox_event
                                WHERE aggregate_id = ?
                                ORDER BY occurred_at
                                """,
                                (rs, rowNum) -> new StoredEvent(
                                                rs.getString("aggregate_type"),
                                                rs.getString("event_type"),
                                                objectMapper.readValue(rs.getString("payload"),
                                                                BookingEventPayload.class)),
                                String.valueOf(bookingId));
        }

        private static List<String> eventTypes(List<StoredEvent> events) {
                return events.stream().map(StoredEvent::eventType).toList();
        }

        private long eventCount() {
                return jdbcTemplate.queryForObject(
                                "SELECT count(*) FROM outbox_event WHERE payload->>'propertyId' = ?",
                                Long.class, String.valueOf(property.getId()));
        }

        private long bookingCount() {
                return bookingRepository.count(BookingSpecifications.hasPropertyId(property.getId()));
        }

        private static void shutDown(ExecutorService executor) throws InterruptedException {
                executor.shutdown();
                if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                        executor.shutdownNow();
                        if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                                fail("Worker threads did not terminate");
                        }
                }
        }

        private static void runQuietly(Runnable step) {
                try {
                        step.run();
                } catch (RuntimeException e) {
                        log.warn("Cleanup step failed", e);
                }
        }
}
