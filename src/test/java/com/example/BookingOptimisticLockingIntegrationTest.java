package com.example;

import com.example.booking_api.BookingApiApplication;
import com.example.dto.BookingResponse;
import com.example.entities.Booking;
import com.example.entities.Property;
import com.example.entities.User;
import com.example.enums.BookingStatus;
import com.example.repository.BookingRepository;
import com.example.repository.BookingSpecifications;
import com.example.repository.PropertyRepository;
import com.example.repository.UserRepository;
import com.example.service.BookingService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;

// Not @Transactional: the competing transactions must each commit for real.
@SpringBootTest(classes = BookingApiApplication.class)
@ActiveProfiles("test")
class BookingOptimisticLockingIntegrationTest {

        private static final Logger log = LoggerFactory.getLogger(BookingOptimisticLockingIntegrationTest.class);

        @Autowired
        private BookingService bookingService;

        // The real repository, wrapped so the test can pause a transaction right
        // after confirmBooking()/cancelBooking() has loaded the booking. Production
        // code is unchanged; the service is injected with this spy.
        @MockitoSpyBean
        private BookingRepository bookingRepository;

        @Autowired
        private UserRepository userRepository;

        @Autowired
        private PropertyRepository propertyRepository;

        private User user;
        private Property property;

        @AfterEach
        void cleanUp() {
                // Each step runs even if an earlier one fails, and works with partial
                // setup: whatever was created is removed.
                runQuietly(() -> {
                        if (property != null) {
                                bookingRepository.deleteAll(bookingRepository.findAll(
                                                BookingSpecifications.hasPropertyId(property.getId())));
                        }
                });
                runQuietly(() -> {
                        if (property != null) {
                                propertyRepository.deleteById(property.getId());
                        }
                });
                runQuietly(() -> {
                        if (user != null) {
                                userRepository.deleteById(user.getId());
                        }
                });
                property = null;
                user = null;
        }

        @Test
        void shouldRejectStatusChangeBasedOnStaleRead() throws Exception {
                Long id = createPendingBooking();

                // Only the confirming thread is paused after its read.
                ReadGate gate = installReadGate(id, 1);
                ExecutorService executor = Executors.newSingleThreadExecutor();
                try {
                        // Transaction A: the real confirmBooking(). It loads PENDING at
                        // version 0, then pauses before its status check and write.
                        Future<BookingResponse> confirm = executor.submit(gated(() -> bookingService.confirmBooking(id)));
                        gate.awaitArrivals();

                        // Transaction B: the real cancelBooking(), committing while A is paused.
                        assertEquals(BookingStatus.CANCELLED, bookingService.cancelBooking(id).getStatus());
                        gate.release();

                        // A passes its PENDING check (it read PENDING), but its write is
                        // based on version 0 while the row is now at version 1.
                        ExecutionException failure = assertThrows(ExecutionException.class,
                                        () -> confirm.get(15, TimeUnit.SECONDS));
                        assertInstanceOf(OptimisticLockingFailureException.class, failure.getCause());
                } finally {
                        gate.release();
                        shutDown(executor);
                }

                // The cancellation stands; the stale confirmation was not applied.
                Booking reloaded = bookingRepository.findById(id).orElseThrow();
                assertEquals(BookingStatus.CANCELLED, reloaded.getStatus());
                assertEquals(1L, reloaded.getVersion());
        }

        @Test
        void shouldAllowOnlyOneOfTwoConcurrentStatusChanges() throws Exception {
                // 1. One PENDING booking at version 0.
                Long id = createPendingBooking();

                // Both transactions are paused after loading the booking, so both
                // read PENDING at version 0 before either writes.
                ReadGate gate = installReadGate(id, 2);
                ExecutorService executor = Executors.newFixedThreadPool(2);
                try {
                        // 2–4. Two independent transactions running the real service methods.
                        Future<BookingResponse> confirm = executor.submit(gated(() -> bookingService.confirmBooking(id)));
                        Future<BookingResponse> cancel = executor.submit(gated(() -> bookingService.cancelBooking(id)));

                        gate.awaitArrivals();
                        gate.release();

                        List<BookingStatus> succeeded = new ArrayList<>();
                        List<Throwable> failed = new ArrayList<>();
                        for (Future<BookingResponse> attempt : List.of(confirm, cancel)) {
                                try {
                                        succeeded.add(attempt.get(15, TimeUnit.SECONDS).getStatus());
                                } catch (ExecutionException e) {
                                        failed.add(e.getCause());
                                }
                        }

                        // 5. Exactly one transaction succeeds.
                        assertEquals(1, succeeded.size(), "Exactly one status change should succeed");

                        // 6. The other hits an optimistic locking failure.
                        assertEquals(1, failed.size(), "Exactly one status change should fail");
                        assertInstanceOf(OptimisticLockingFailureException.class, failed.get(0));

                        // 7. The final state is the winner's status, at version 1.
                        Booking reloaded = bookingRepository.findById(id).orElseThrow();
                        assertEquals(succeeded.get(0), reloaded.getStatus());
                        assertEquals(1L, reloaded.getVersion());
                } finally {
                        gate.release();
                        shutDown(executor);
                }
        }

        @Test
        void shouldIncrementVersionOnEachStatusChange() {
                Long id = createPendingBooking();

                bookingService.confirmBooking(id);
                assertEquals(1L, bookingRepository.findById(id).orElseThrow().getVersion());

                bookingService.cancelBooking(id);
                assertEquals(2L, bookingRepository.findById(id).orElseThrow().getVersion());
        }

        // ---- Test-only coordination ----

        // Marks the threads whose reads are paused. Other threads, including the
        // test thread and Transaction B in the stale-read test, pass straight through.
        private static final ThreadLocal<Boolean> GATED = ThreadLocal.withInitial(() -> false);

        private static <T> Callable<T> gated(Callable<T> task) {
                return () -> {
                        GATED.set(true);
                        try {
                                return task.call();
                        } finally {
                                GATED.remove();
                        }
                };
        }

        /**
         * Pauses gated threads inside findById(bookingId), after the real query has
         * returned. The service method has then loaded the booking but not yet
         * checked its status or written.
         */
        private ReadGate installReadGate(Long bookingId, int expectedArrivals) {
                ReadGate gate = new ReadGate(expectedArrivals);
                // Spring Data repositories are JDK proxies, so @MockitoSpyBean wraps
                // them in an interface mock whose default answer forwards to the real
                // repository. callRealMethod() can't be used on an interface method;
                // the default answer runs the real query instead.
                Answer<?> realRepository = mockingDetails(bookingRepository)
                                .getMockCreationSettings().getDefaultAnswer();
                doAnswer(invocation -> {
                        Object result = realRepository.answer(invocation);
                        if (GATED.get() && bookingId.equals(invocation.getArgument(0))) {
                                gate.arriveAndWait();
                        }
                        return result;
                }).when(bookingRepository).findById(any());
                return gate;
        }

        private static final class ReadGate {
                private final CountDownLatch arrived;
                private final CountDownLatch released = new CountDownLatch(1);

                ReadGate(int expectedArrivals) {
                        this.arrived = new CountDownLatch(expectedArrivals);
                }

                void arriveAndWait() throws InterruptedException {
                        arrived.countDown();
                        if (!released.await(15, TimeUnit.SECONDS)) {
                                throw new IllegalStateException("Read gate was never released");
                        }
                }

                void awaitArrivals() throws InterruptedException {
                        assertTrue(arrived.await(15, TimeUnit.SECONDS),
                                        "Transactions did not load the booking in time");
                }

                void release() {
                        released.countDown();
                }
        }

        // ---- Helpers ----

        private Long createPendingBooking() {
                user = new User();
                user.setName("Locking Test User");
                user.setEmail("locking-test-" + UUID.randomUUID() + "@example.com");
                user = userRepository.saveAndFlush(user);

                property = new Property();
                property.setName("Locking Test Property");
                property.setLocation("London");
                property.setNightlyRate(new BigDecimal("120.00"));
                property = propertyRepository.saveAndFlush(property);

                Booking booking = new Booking();
                booking.setUser(user);
                booking.setProperty(property);
                booking.setStayDates(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 4));
                booking.setStatus(BookingStatus.PENDING);
                booking = bookingRepository.saveAndFlush(booking);

                assertEquals(BookingStatus.PENDING, booking.getStatus());
                assertEquals(0L, booking.getVersion());
                return booking.getId();
        }

        // Always stops the worker threads: graceful shutdown first, forced if that
        // times out. Fails the test if threads are still running afterwards, since
        // they could still hold database locks.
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
