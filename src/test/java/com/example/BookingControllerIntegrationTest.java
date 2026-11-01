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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = BookingApiApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class BookingControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PropertyRepository propertyRepository;

    @Autowired
    private EntityManager entityManager;

    @Test
    void shouldConfirmPendingBooking() throws Exception {
        User user = new User();
        user.setName("Test User");
        user.setEmail("confirm-test@example.com");
        user = userRepository.save(user);

        Property property = new Property();
        property.setName("Test Property");
        property.setLocation("London");
        property.setNightlyRate(new java.math.BigDecimal("120.00"));
        property = propertyRepository.save(property);

        Booking booking = new Booking();
        booking.setUser(user);
        booking.setProperty(property);
        booking.setStayDates(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3));
        booking.setStatus(BookingStatus.PENDING);
        booking = bookingRepository.save(booking);

        mockMvc.perform(post("/api/bookings/{id}/confirm", booking.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(booking.getId()))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));
    }

    @Test
    void shouldReturn409WhenConfirmingCancelledBooking() throws Exception {
        User user = new User();
        user.setName("Cancelled Test User");
        user.setEmail("cancelled-test@example.com");
        user = userRepository.save(user);

        Property property = new Property();
        property.setName("Cancelled Test Property");
        property.setLocation("London");
        property.setNightlyRate(new java.math.BigDecimal("120.00"));
        property = propertyRepository.save(property);

        Booking booking = new Booking();
        booking.setUser(user);
        booking.setProperty(property);
        booking.setStayDates(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3));
        booking.setStatus(BookingStatus.CANCELLED);
        booking = bookingRepository.save(booking);

        mockMvc.perform(post("/api/bookings/{id}/confirm", booking.getId()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error")
                        .value("Only pending bookings can be confirmed"));
    }

    @Test
    void shouldListBookings() throws Exception {
        // A different user and property per booking, so lazy loading
        // has to fetch each one separately.
        for (int i = 1; i <= 3; i++) {
            User user = new User();
            user.setName("List Test User " + i);
            user.setEmail("list-test-" + UUID.randomUUID() + "@example.com");
            user = userRepository.save(user);

            Property property = new Property();
            property.setName("List Test Property " + i);
            property.setLocation("London");
            property.setNightlyRate(new java.math.BigDecimal("120.00"));
            property = propertyRepository.save(property);

            Booking booking = new Booking();
            booking.setUser(user);
            booking.setProperty(property);
            booking.setStayDates(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3));
            booking.setStatus(BookingStatus.PENDING);
            bookingRepository.save(booking);
        }

        // Write the data, then empty the persistence context so the request
        // has to load everything from the database, as a real request would.
        entityManager.flush();
        entityManager.clear();

        System.out.println("===== GET /api/bookings: SQL START =====");
        mockMvc.perform(get("/api/bookings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(3));
        System.out.println("===== GET /api/bookings: SQL END =====");
    }
}