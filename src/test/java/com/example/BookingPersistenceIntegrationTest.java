
package com.example;

import com.example.booking_api.BookingApiApplication;
import com.example.entities.Booking;
import com.example.entities.Property;
import com.example.entities.User;
import com.example.enums.BookingStatus;
import com.example.repository.BookingRepository;
import com.example.repository.PropertyRepository;
import com.example.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import com.example.repository.BookingSpecifications;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = BookingApiApplication.class)
@ActiveProfiles("test")
@Transactional
class BookingPersistenceIntegrationTest {
        @Autowired
        private TransactionTemplate transactionTemplate;

        @Autowired
        private EntityManager entityManager;

        @Autowired
        private BookingRepository bookingRepository;

        @Autowired
        private UserRepository userRepository;

        @Autowired
        private PropertyRepository propertyRepository;

        @Test
        void shouldPersistBookingWithUserAndProperty() {
                User user = new User();
                user.setName("Integration Test User");
                user.setEmail("integration-test@example.com");
                user = userRepository.saveAndFlush(user);

                Property property = new Property();
                property.setName("Integration Test Property");
                property.setLocation("London");
                property.setNightlyRate(new BigDecimal("120.00"));
                property = propertyRepository.saveAndFlush(property);

                Booking booking = new Booking();
                booking.setUser(user);
                booking.setProperty(property);
                booking.setStayDates(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3));
                booking.setStatus(BookingStatus.PENDING);

                Booking saved = bookingRepository.saveAndFlush(booking);

                assertNotNull(saved.getId());
                assertEquals(user.getId(), saved.getUser().getId());
                assertEquals(property.getId(), saved.getProperty().getId());
                assertEquals(BookingStatus.PENDING, saved.getStatus());

                Booking retrieved = bookingRepository.findById(saved.getId())
                                .orElseThrow();

                assertEquals("Integration Test User",
                                retrieved.getUser().getName());
                assertEquals("Integration Test Property",
                                retrieved.getProperty().getName());
        }

        @Test
        void shouldFilterBookingsByStatusAndUser() {
                User user = new User();
                user.setName("Filter Test User");
                user.setEmail("filter-test@example.com");
                user = userRepository.saveAndFlush(user);

                Property property = new Property();
                property.setName("Filter Test Property");
                property.setLocation("London");
                property.setNightlyRate(new BigDecimal("120.00"));
                property = propertyRepository.saveAndFlush(property);

                Booking pending = new Booking();
                pending.setUser(user);
                pending.setProperty(property);
                pending.setStayDates(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3));
                pending.setStatus(BookingStatus.PENDING);
                bookingRepository.save(pending);

                Booking cancelled = new Booking();
                cancelled.setUser(user);
                cancelled.setProperty(property);
                cancelled.setStayDates(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 4));
                cancelled.setStatus(BookingStatus.CANCELLED);
                bookingRepository.save(cancelled);

                bookingRepository.flush();

                Page<Booking> results = bookingRepository.findAll(
                                BookingSpecifications.hasStatus(BookingStatus.PENDING)
                                                .and(BookingSpecifications.hasUserId(user.getId())),
                                PageRequest.of(0, 5));

                assertEquals(1, results.getTotalElements());
                assertEquals(BookingStatus.PENDING,
                                results.getContent().get(0).getStatus());
                assertEquals(user.getId(),
                                results.getContent().get(0).getUser().getId());
        }

        @Test
        void shouldPersistBookingStatusAfterConfirmation() {
                User user = new User();
                user.setName("Transaction Test User");
                user.setEmail("transaction-test@example.com");
                user = userRepository.save(user);

                Property property = new Property();
                property.setName("Transaction Test Property");
                property.setLocation("London");
                property.setNightlyRate(new BigDecimal("120.00"));
                property = propertyRepository.save(property);

                Booking booking = new Booking();
                booking.setUser(user);
                booking.setProperty(property);
                booking.setStayDates(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3));
                booking.setStatus(BookingStatus.PENDING);
                booking = bookingRepository.saveAndFlush(booking);

                Long bookingId = booking.getId();

                booking.setStatus(BookingStatus.CONFIRMED);
                bookingRepository.saveAndFlush(booking);

                bookingRepository.flush();
                entityManager.clear();

                Booking reloaded = bookingRepository.findById(bookingId)
                                .orElseThrow();

                assertEquals(BookingStatus.CONFIRMED, reloaded.getStatus());
        }
}
