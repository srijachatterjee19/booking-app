package com.example;

import com.example.booking_api.BookingApiApplication;
import com.example.dto.BookingResponse;
import com.example.dto.CreateBookingRequest;
import com.example.entities.Property;
import com.example.entities.User;
import com.example.exceptions.PropertyUnavailableException;
import com.example.repository.BookingRepository;
import com.example.repository.BookingSpecifications;
import com.example.repository.PropertyRepository;
import com.example.repository.UserRepository;
import com.example.service.BookingService;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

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

// Deliberately NOT @Transactional: each thread must run its own real
// transaction, and the setup data must be committed so both threads can see it.
@SpringBootTest(classes = BookingApiApplication.class)
@ActiveProfiles("test")
class BookingConcurrencyIntegrationTest {

        // Spring-managed proxy, so every call runs inside @Transactional.
        @Autowired
        private BookingService bookingService;

        @Autowired
        private BookingRepository bookingRepository;

        @Autowired
        private UserRepository userRepository;

        @Autowired
        private PropertyRepository propertyRepository;

        private User user;
        private Property property;

        @AfterEach
        void cleanUp() {
                if (property != null) {
                        bookingRepository.deleteAll(bookingRepository.findAll(
                                        BookingSpecifications.hasPropertyId(property.getId())));
                        propertyRepository.delete(property);
                }
                if (user != null) {
                        userRepository.delete(user);
                }
        }

        @Test
        void shouldAllowOnlyOneOfTwoConcurrentOverlappingBookings() throws Exception {
                user = new User();
                user.setName("Concurrency Test User");
                user.setEmail("concurrency-test-" + UUID.randomUUID() + "@example.com");
                user = userRepository.saveAndFlush(user);

                property = new Property();
                property.setName("Concurrency Test Property");
                property.setLocation("London");
                property.setNightlyRate(new BigDecimal("120.00"));
                property = propertyRepository.saveAndFlush(property);

                CreateBookingRequest first = new CreateBookingRequest(
                                user.getId(), property.getId(),
                                LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 15));
                CreateBookingRequest second = new CreateBookingRequest(
                                user.getId(), property.getId(),
                                LocalDate.of(2026, 12, 12), LocalDate.of(2026, 12, 17));

                int threads = 2;
                ExecutorService executor = Executors.newFixedThreadPool(threads);
                CountDownLatch ready = new CountDownLatch(threads);
                CountDownLatch start = new CountDownLatch(1);

                List<Future<BookingResponse>> futures = new ArrayList<>();
                for (CreateBookingRequest request : List.of(first, second)) {
                        Callable<BookingResponse> task = () -> {
                                ready.countDown();
                                start.await();
                                return bookingService.createBooking(request);
                        };
                        futures.add(executor.submit(task));
                }

                // Release both threads together once they are both waiting.
                assertTrue(ready.await(5, TimeUnit.SECONDS), "Threads did not start in time");
                start.countDown();

                int successes = 0;
                List<Throwable> failures = new ArrayList<>();
                try {
                        for (Future<BookingResponse> future : futures) {
                                try {
                                        assertNotNull(future.get(10, TimeUnit.SECONDS));
                                        successes++;
                                } catch (ExecutionException e) {
                                        failures.add(e.getCause());
                                }
                        }
                } finally {
                        // Both futures are done (or timed out), so let the pool finish
                        // gracefully; only force it if it doesn't stop in time.
                        executor.shutdown();
                        if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                                executor.shutdownNow();
                                fail("Executor did not terminate in time");
                        }
                }

                assertEquals(1, successes, "Exactly one booking should succeed");
                assertEquals(1, failures.size(), "Exactly one booking should fail");
                assertInstanceOf(PropertyUnavailableException.class, failures.get(0));

                long persisted = bookingRepository.count(
                                BookingSpecifications.hasPropertyId(property.getId()));
                assertEquals(1, persisted, "Only one booking should be persisted");
        }
}
