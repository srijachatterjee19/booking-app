package com.example;

import com.example.booking_api.BookingApiApplication;
import com.example.entities.Booking;
import com.example.entities.Property;
import com.example.entities.User;
import com.example.enums.BookingStatus;
import com.example.repository.BookingDateRange;
import com.example.repository.BookingRepository;
import com.example.repository.PropertyRepository;
import com.example.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@SpringBootTest(classes = BookingApiApplication.class)
@ActiveProfiles("test")
@Transactional
class BookingAvailabilityRepositoryIntegrationTest {

        private static final LocalDate MONTH_START = LocalDate.of(2026, 12, 1);
        private static final LocalDate MONTH_END = LocalDate.of(2027, 1, 1);
        private static final List<BookingStatus> ACTIVE_STATUSES =
                        List.of(BookingStatus.PENDING, BookingStatus.CONFIRMED);

        @Autowired
        private BookingRepository bookingRepository;

        @Autowired
        private UserRepository userRepository;

        @Autowired
        private PropertyRepository propertyRepository;

        @Test
        void shouldReturnActiveBookingDateRangesOverlappingTheMonth() {
                User user = new User();
                user.setName("Availability Test User");
                user.setEmail("availability-test@example.com");
                user = userRepository.save(user);

                Property property = new Property();
                property.setName("Availability Test Property");
                property.setLocation("London");
                property.setNightlyRate(new BigDecimal("120.00"));
                property = propertyRepository.save(property);

                // Entirely inside the month
                saveBooking(user, property,
                                LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 14),
                                BookingStatus.CONFIRMED);

                // Starts before the month, ends inside it
                saveBooking(user, property,
                                LocalDate.of(2026, 11, 28), LocalDate.of(2026, 12, 3),
                                BookingStatus.PENDING);

                // Starts inside the month, ends after it
                saveBooking(user, property,
                                LocalDate.of(2026, 12, 29), LocalDate.of(2027, 1, 2),
                                BookingStatus.CONFIRMED);

                // Cancelled: must be excluded
                saveBooking(user, property,
                                LocalDate.of(2026, 12, 18), LocalDate.of(2026, 12, 20),
                                BookingStatus.CANCELLED);

                // Outside the month: must be excluded
                saveBooking(user, property,
                                LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12),
                                BookingStatus.CONFIRMED);

                bookingRepository.flush();

                List<BookingDateRange> ranges = bookingRepository.findBookingDateRangesForAvailability(
                                property.getId(), MONTH_START, MONTH_END, ACTIVE_STATUSES);

                assertThat(ranges)
                                .extracting(BookingDateRange::getCheckInDate, BookingDateRange::getCheckOutDate)
                                .containsExactlyInAnyOrder(
                                                tuple(LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 14)),
                                                tuple(LocalDate.of(2026, 11, 28), LocalDate.of(2026, 12, 3)),
                                                tuple(LocalDate.of(2026, 12, 29), LocalDate.of(2027, 1, 2)));
        }

        @Test
        void shouldExcludeBookingsFromOtherProperties() {
                User user = new User();
                user.setName("Other Property Test User");
                user.setEmail("other-property-test@example.com");
                user = userRepository.save(user);

                Property property = new Property();
                property.setName("Queried Property");
                property.setLocation("London");
                property.setNightlyRate(new BigDecimal("120.00"));
                property = propertyRepository.save(property);

                Property otherProperty = new Property();
                otherProperty.setName("Other Property");
                otherProperty.setLocation("London");
                otherProperty.setNightlyRate(new BigDecimal("120.00"));
                otherProperty = propertyRepository.save(otherProperty);

                saveBooking(user, property,
                                LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 14),
                                BookingStatus.CONFIRMED);

                // Active and overlapping the month, but on a different property
                saveBooking(user, otherProperty,
                                LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 8),
                                BookingStatus.CONFIRMED);

                bookingRepository.flush();

                List<BookingDateRange> ranges = bookingRepository.findBookingDateRangesForAvailability(
                                property.getId(), MONTH_START, MONTH_END, ACTIVE_STATUSES);

                assertThat(ranges)
                                .extracting(BookingDateRange::getCheckInDate, BookingDateRange::getCheckOutDate)
                                .containsExactly(
                                                tuple(LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 14)));
        }

        @Test
        void shouldExcludeBookingsTouchingMonthBoundaries() {
                User user = new User();
                user.setName("Boundary Test User");
                user.setEmail("boundary-test@example.com");
                user = userRepository.save(user);

                Property property = new Property();
                property.setName("Boundary Test Property");
                property.setLocation("London");
                property.setNightlyRate(new BigDecimal("120.00"));
                property = propertyRepository.save(property);

                // Checks out on December 1: check-out is exclusive, so no December night is booked
                saveBooking(user, property,
                                LocalDate.of(2026, 11, 28), LocalDate.of(2026, 12, 1),
                                BookingStatus.CONFIRMED);

                // Checks in on January 1: monthEnd is exclusive, so it starts after December
                saveBooking(user, property,
                                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 4),
                                BookingStatus.CONFIRMED);

                bookingRepository.flush();

                List<BookingDateRange> ranges = bookingRepository.findBookingDateRangesForAvailability(
                                property.getId(), MONTH_START, MONTH_END, ACTIVE_STATUSES);

                assertThat(ranges).isEmpty();
        }

        private void saveBooking(User user, Property property,
                        LocalDate checkIn, LocalDate checkOut, BookingStatus status) {
                Booking booking = new Booking();
                booking.setUser(user);
                booking.setProperty(property);
                booking.setStayDates(checkIn, checkOut);
                booking.setStatus(status);
                bookingRepository.save(booking);
        }
}
