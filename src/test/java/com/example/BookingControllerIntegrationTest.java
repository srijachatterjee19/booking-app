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

import static org.junit.jupiter.api.Assertions.assertTrue;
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

    @Test
    void shouldDefaultToSortingBookingsByIdAscending() throws Exception {
        User user = createUser();
        Property property = createProperty();

        // Check-in dates run backwards, so date order differs from id order.
        // Ids are generated in insertion order: first < second < third.
        Booking first = createBooking(user, property, LocalDate.of(2026, 12, 20), BookingStatus.PENDING);
        Booking second = createBooking(user, property, LocalDate.of(2026, 12, 10), BookingStatus.PENDING);
        Booking third = createBooking(user, property, LocalDate.of(2026, 12, 1), BookingStatus.PENDING);
        assertTrue(first.getId() < second.getId() && second.getId() < third.getId());

        mockMvc.perform(get("/api/bookings")
                        .param("propertyId", property.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(3))
                .andExpect(jsonPath("$.content[0].id").value(first.getId()))
                .andExpect(jsonPath("$.content[1].id").value(second.getId()))
                .andExpect(jsonPath("$.content[2].id").value(third.getId()));
    }

    @Test
    void shouldSortBookingsByCheckInDateDescending() throws Exception {
        User user = createUser();
        Property property = createProperty();

        // Inserted out of date order, so id order differs from the expected order.
        Booking middle = createBooking(user, property, LocalDate.of(2026, 12, 10), BookingStatus.PENDING);
        Booking earliest = createBooking(user, property, LocalDate.of(2026, 12, 1), BookingStatus.PENDING);
        Booking latest = createBooking(user, property, LocalDate.of(2026, 12, 20), BookingStatus.PENDING);

        mockMvc.perform(get("/api/bookings")
                        .param("propertyId", property.getId().toString())
                        .param("sort", "checkInDate,desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(3))
                .andExpect(jsonPath("$.content[0].checkInDate").value("2026-12-20"))
                .andExpect(jsonPath("$.content[1].checkInDate").value("2026-12-10"))
                .andExpect(jsonPath("$.content[2].checkInDate").value("2026-12-01"))
                .andExpect(jsonPath("$.content[0].id").value(latest.getId()))
                .andExpect(jsonPath("$.content[1].id").value(middle.getId()))
                .andExpect(jsonPath("$.content[2].id").value(earliest.getId()));
    }

    @Test
    void shouldSupportMultipleSortFields() throws Exception {
        User user = createUser();
        Property property = createProperty();

        Booking confirmedLate = createBooking(user, property, LocalDate.of(2026, 12, 20), BookingStatus.CONFIRMED);
        Booking pendingLate = createBooking(user, property, LocalDate.of(2026, 12, 15), BookingStatus.PENDING);
        Booking confirmedEarly = createBooking(user, property, LocalDate.of(2026, 12, 5), BookingStatus.CONFIRMED);
        Booking pendingEarly = createBooking(user, property, LocalDate.of(2026, 12, 10), BookingStatus.PENDING);

        // status desc first (PENDING before CONFIRMED, as stored strings),
        // then checkInDate asc within each status. This order differs from
        // both id order and check-in date order alone.
        mockMvc.perform(get("/api/bookings")
                        .param("propertyId", property.getId().toString())
                        .param("sort", "status,desc")
                        .param("sort", "checkInDate,asc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(4))
                // Primary sort: status descending
                .andExpect(jsonPath("$.content[0].status").value("PENDING"))
                .andExpect(jsonPath("$.content[1].status").value("PENDING"))
                .andExpect(jsonPath("$.content[2].status").value("CONFIRMED"))
                .andExpect(jsonPath("$.content[3].status").value("CONFIRMED"))
                // Secondary sort: check-in date ascending within each status
                .andExpect(jsonPath("$.content[0].checkInDate").value("2026-12-10"))
                .andExpect(jsonPath("$.content[1].checkInDate").value("2026-12-15"))
                .andExpect(jsonPath("$.content[2].checkInDate").value("2026-12-05"))
                .andExpect(jsonPath("$.content[3].checkInDate").value("2026-12-20"))
                .andExpect(jsonPath("$.content[0].id").value(pendingEarly.getId()))
                .andExpect(jsonPath("$.content[1].id").value(pendingLate.getId()))
                .andExpect(jsonPath("$.content[2].id").value(confirmedEarly.getId()))
                .andExpect(jsonPath("$.content[3].id").value(confirmedLate.getId()));
    }

    private User createUser() {
        User user = new User();
        user.setName("Sort Test User");
        user.setEmail("sort-test-" + UUID.randomUUID() + "@example.com");
        return userRepository.save(user);
    }

    private Property createProperty() {
        Property property = new Property();
        property.setName("Sort Test Property");
        property.setLocation("London");
        property.setNightlyRate(new java.math.BigDecimal("120.00"));
        return propertyRepository.save(property);
    }

    private Booking createBooking(User user, Property property, LocalDate checkIn, BookingStatus status) {
        Booking booking = new Booking();
        booking.setUser(user);
        booking.setProperty(property);
        booking.setStayDates(checkIn, checkIn.plusDays(2));
        booking.setStatus(status);
        return bookingRepository.saveAndFlush(booking);
    }
}