
package com.example;

import com.example.booking_api.BookingApiApplication;
import com.example.entities.Booking;
import com.example.entities.Property;
import com.example.entities.User;
import com.example.enums.BookingStatus;
import com.example.repository.BookingRepository;
import com.example.repository.PropertyRepository;
import com.example.repository.UserRepository;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = BookingApiApplication.class)
@ActiveProfiles("test")
@Transactional
class BookingPersistenceIntegrationTest {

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
                booking.setNumberOfNights(2);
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
}
