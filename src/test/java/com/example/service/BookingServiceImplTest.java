package com.example.service;

import com.example.dto.BookingResponse;
import com.example.dto.CreateBookingRequest;
import com.example.entities.Booking;
import com.example.entities.Property;
import com.example.entities.User;
import com.example.enums.BookingStatus;
import com.example.exceptions.BookingNotFoundException;
import com.example.exceptions.InvalidBookingStateException;
import com.example.exceptions.PropertyNotFoundException;
import com.example.exceptions.UserNotFoundException;
import com.example.monitoring.BookingMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.example.repository.BookingRepository;
import com.example.repository.PropertyRepository;
import com.example.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BookingServiceImplTest {

        @Mock
        private BookingRepository bookingRepository;

        @Mock
        private UserRepository userRepository;

        @Mock
        private PropertyRepository propertyRepository;

        @Mock
        private ApplicationEventPublisher eventPublisher;

        @Mock
        private OutboxService outboxService;

        private BookingService bookingService;

        @BeforeEach
        void setUp() {
                bookingService = new BookingServiceImpl(
                                bookingRepository,
                                userRepository,
                                propertyRepository,
                                eventPublisher,
                                outboxService,
                                new BookingMetrics(new SimpleMeterRegistry()));
        }

        private Booking createBooking(Long id, BookingStatus status) {
                Booking booking = new Booking();
                booking.setId(id);
                booking.setUser(new User());
                booking.setProperty(new Property());
                booking.setStayDates(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 4));
                booking.setStatus(status);

                booking.getUser().setName("Alice");
                booking.getProperty().setName("London Apartment");

                return booking;
        }

        @Test
        void shouldCreateBookingWithPendingStatus() {
                CreateBookingRequest request = new CreateBookingRequest(1L, 2L,
                                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 4));

                User user = new User();
                user.setId(1L);
                user.setName("Alice");
                user.setEmail("alice@example.com");

                Property property = new Property();
                property.setId(2L);
                property.setName("London Apartment");

                when(userRepository.findById(1L))
                                .thenReturn(Optional.of(user));

                when(propertyRepository.findByIdForUpdate(2L))
                                .thenReturn(Optional.of(property));

                when(bookingRepository.save(any(Booking.class)))
                                .thenAnswer(invocation -> {
                                        Booking saved = invocation.getArgument(0);
                                        saved.setId(1L);
                                        return saved;
                                });

                BookingResponse created = bookingService.createBooking(request);

                assertEquals(1L, created.getId());
                assertEquals("Alice", created.getCustomerName());
                assertEquals("London Apartment", created.getPropertyName());
                assertEquals(3, created.getNumberOfNights());
                assertEquals(BookingStatus.PENDING, created.getStatus());

                verify(bookingRepository).save(any(Booking.class));
        }

        @Test
        void shouldRetrieveExistingBooking() {
                Booking booking = createBooking(1L, BookingStatus.PENDING);
                when(bookingRepository.findById(1L)).thenReturn(Optional.of(booking));

                BookingResponse retrieved = bookingService.getBookingById(1L);

                assertNotNull(retrieved);
                assertEquals("Alice", retrieved.getCustomerName());
        }

        @Test
        void shouldThrowExceptionWhenBookingDoesNotExist() {
                when(bookingRepository.findById(999L)).thenReturn(Optional.empty());

                BookingNotFoundException exception = assertThrows(
                                BookingNotFoundException.class,
                                () -> bookingService.getBookingById(999L));

                assertEquals(
                                "Booking not found with id: 999",
                                exception.getMessage());
        }

        @Test
        void shouldCancelBooking() {
                Booking booking = createBooking(1L, BookingStatus.PENDING);
                when(bookingRepository.findById(1L)).thenReturn(Optional.of(booking));
                when(bookingRepository.save(booking)).thenReturn(booking);

                BookingResponse cancelled = bookingService.cancelBooking(1L);

                assertEquals(BookingStatus.CANCELLED, cancelled.getStatus());
                verify(bookingRepository).save(booking);
        }

        @Test
        void shouldReturnAllBookings() {
                Pageable pageable = PageRequest.of(0, 10);
                when(bookingRepository.findAll(pageable)).thenReturn(new PageImpl<>(List.of(
                                createBooking(1L, BookingStatus.PENDING),
                                createBooking(2L, BookingStatus.PENDING))));

                Page<BookingResponse> bookings = bookingService.getAllBookings(pageable);

                assertEquals(2, bookings.getContent().size());
        }

        @Test
        void shouldThrowExceptionWhenUserDoesNotExist() {
                CreateBookingRequest request = new CreateBookingRequest();
                request.setUserId(999L);
                request.setPropertyId(1L);
                request.setCheckInDate(LocalDate.of(2026, 12, 1));
                request.setCheckOutDate(LocalDate.of(2026, 12, 3));

                when(userRepository.findById(999L))
                                .thenReturn(Optional.empty());

                assertThrows(UserNotFoundException.class,
                                () -> bookingService.createBooking(request));

                verify(bookingRepository, never()).save(any(Booking.class));
        }

        @Test
        void shouldThrowExceptionWhenPropertyDoesNotExist() {
                CreateBookingRequest request = new CreateBookingRequest();
                request.setUserId(1L);
                request.setPropertyId(999L);
                request.setCheckInDate(LocalDate.of(2026, 12, 1));
                request.setCheckOutDate(LocalDate.of(2026, 12, 3));

                User user = new User();
                user.setId(1L);
                user.setName("Test User");
                user.setEmail("test@example.com");

                when(userRepository.findById(1L))
                                .thenReturn(Optional.of(user));
                when(propertyRepository.findByIdForUpdate(999L))
                                .thenReturn(Optional.empty());

                assertThrows(PropertyNotFoundException.class,
                                () -> bookingService.createBooking(request));

                verify(bookingRepository, never()).save(any(Booking.class));
        }

        @Test
        void shouldThrowExceptionWhenCancellingAlreadyCancelledBooking() {
                Booking booking = createBooking(1L, BookingStatus.CANCELLED);

                when(bookingRepository.findById(1L))
                                .thenReturn(Optional.of(booking));

                assertThrows(InvalidBookingStateException.class,
                                () -> bookingService.cancelBooking(1L));

                verify(bookingRepository, never()).save(any(Booking.class));
        }

        @Test
        void shouldConfirmPendingBooking() {
                Booking booking = createBooking(1L, BookingStatus.PENDING);

                when(bookingRepository.findById(1L))
                                .thenReturn(Optional.of(booking));
                when(bookingRepository.save(any(Booking.class)))
                                .thenAnswer(invocation -> invocation.getArgument(0));

                BookingResponse response = bookingService.confirmBooking(1L);

                assertEquals(BookingStatus.CONFIRMED, booking.getStatus());
                assertEquals(BookingStatus.CONFIRMED, response.getStatus());

                verify(bookingRepository).save(booking);
        }

        @Test
        void shouldRejectConfirmingAlreadyConfirmedBooking() {
                Booking booking = createBooking(1L, BookingStatus.CONFIRMED);

                when(bookingRepository.findById(1L))
                                .thenReturn(Optional.of(booking));

                assertThrows(
                                InvalidBookingStateException.class,
                                () -> bookingService.confirmBooking(1L));

                verify(bookingRepository, never()).save(any(Booking.class));
        }

        @Test
        void shouldRejectConfirmingCancelledBooking() {
                Booking booking = createBooking(1L, BookingStatus.CANCELLED);

                when(bookingRepository.findById(1L))
                                .thenReturn(Optional.of(booking));

                assertThrows(
                                InvalidBookingStateException.class,
                                () -> bookingService.confirmBooking(1L));

                verify(bookingRepository, never()).save(any(Booking.class));
        }

        @Test
        void shouldThrowExceptionWhenConfirmingNonexistentBooking() {
                when(bookingRepository.findById(99L))
                                .thenReturn(Optional.empty());

                assertThrows(
                                BookingNotFoundException.class,
                                () -> bookingService.confirmBooking(99L));

                verify(bookingRepository, never()).save(any(Booking.class));
        }
}
