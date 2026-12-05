package com.example.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import com.example.booking_api.availability.event.AvailabilityChangedEvent;
import com.example.dto.BookingResponse;
import com.example.dto.CreateBookingRequest;
import com.example.entities.Booking;
import com.example.entities.Property;
import com.example.entities.User;
import com.example.enums.BookingStatus;
import com.example.exceptions.BookingNotFoundException;
import com.example.exceptions.InvalidBookingStateException;
import com.example.exceptions.PropertyNotFoundException;
import com.example.exceptions.PropertyUnavailableException;
import com.example.exceptions.UserNotFoundException;
import com.example.monitoring.BookingMetrics;
import com.example.repository.BookingRepository;
import com.example.repository.PropertyRepository;
import com.example.repository.UserRepository;
import com.example.repository.BookingSpecifications;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@Transactional(readOnly = true)
public class BookingServiceImpl implements BookingService {

        private static final Logger log = LoggerFactory.getLogger(BookingServiceImpl.class);

        private final BookingRepository bookingRepository;
        private final UserRepository userRepository;
        private final PropertyRepository propertyRepository;
        private final ApplicationEventPublisher eventPublisher;
        private final OutboxService outboxService;
        private final BookingMetrics bookingMetrics;

        public BookingServiceImpl(BookingRepository bookingRepository,
                        UserRepository userRepository,
                        PropertyRepository propertyRepository,
                        ApplicationEventPublisher eventPublisher,
                        OutboxService outboxService,
                        BookingMetrics bookingMetrics) {
                this.bookingRepository = bookingRepository;
                this.userRepository = userRepository;
                this.propertyRepository = propertyRepository;
                this.eventPublisher = eventPublisher;
                this.outboxService = outboxService;
                this.bookingMetrics = bookingMetrics;
        }

        @Override
        @Transactional
        public BookingResponse createBooking(CreateBookingRequest request) {
                User user = userRepository.findById(request.getUserId())
                                .orElseThrow(() -> new UserNotFoundException(request.getUserId()));

                // Locks the property row until this transaction ends, so concurrent
                // bookings for the same property run the availability check one at a time.
                Property property = propertyRepository.findByIdForUpdate(request.getPropertyId())
                                .orElseThrow(() -> new PropertyNotFoundException(request.getPropertyId()));

                List<BookingStatus> activeStatuses = List.of(BookingStatus.PENDING, BookingStatus.CONFIRMED);

                boolean overlapping = bookingRepository.existsOverlappingBooking(
                                property.getId(),
                                request.getCheckInDate(),
                                request.getCheckOutDate(),
                                activeStatuses);

                if (overlapping) {
                        log.info("Booking rejected: property {} unavailable from {} to {}",
                                        property.getId(), request.getCheckInDate(), request.getCheckOutDate());
                        throw new PropertyUnavailableException(
                                        property.getId(), request.getCheckInDate(), request.getCheckOutDate());
                }

                Booking booking = new Booking();
                booking.setUser(user);
                booking.setProperty(property);
                booking.setStayDates(request.getCheckInDate(), request.getCheckOutDate());
                booking.setStatus(BookingStatus.PENDING);
                Booking saved = bookingRepository.save(booking);

                // Same transaction as the booking insert: both commit or neither does.
                outboxService.recordBookingCreated(saved);

                eventPublisher.publishEvent(
                                new AvailabilityChangedEvent(
                                                saved.getProperty().getId(),
                                                saved.getCheckInDate(),
                                                saved.getCheckOutDate()));

                bookingMetrics.bookingCreated();

                log.info("Booking {} created for property {} by user {}",
                                saved.getId(), property.getId(), user.getId());

                return toResponse(saved);
        }

        @Override
        public BookingResponse getBookingById(Long id) {
                return toResponse(findBooking(id));
        }

        @Override
        public Page<BookingResponse> getAllBookings(Pageable pageable) {
                return bookingRepository.findAll(pageable)
                                .map(this::toResponse);
        }

        @Override
        @Transactional
        public BookingResponse cancelBooking(Long id) {
                Booking booking = bookingRepository.findById(id)
                                .orElseThrow(() -> new BookingNotFoundException(id));

                if (booking.getStatus() == BookingStatus.CANCELLED) {
                        throw new InvalidBookingStateException(
                                        "Booking is already cancelled");
                }

                booking.setStatus(BookingStatus.CANCELLED);
                Booking saved = bookingRepository.save(booking);
                // Run the version-checked UPDATE now rather than at commit, so a
                // concurrent change fails here, before the success is logged.
                bookingRepository.flush();

                // After the flush, so the payload carries the incremented version
                // and a concurrent change has already failed before the event is saved.
                outboxService.recordBookingCancelled(saved);

                eventPublisher.publishEvent(
                                new AvailabilityChangedEvent(
                                                booking.getProperty().getId(),
                                                booking.getCheckInDate(),
                                                booking.getCheckOutDate()));

                bookingMetrics.bookingCancelled();

                log.info("Booking {} cancelled", saved.getId());

                return toResponse(saved);
        }

        private Booking findBooking(Long id) {
                return bookingRepository.findById(id)
                                .orElseThrow(() -> new BookingNotFoundException(id));
        }

        private BookingResponse toResponse(Booking booking) {
                return new BookingResponse(
                                booking.getId(),
                                booking.getUser().getName(),
                                booking.getProperty().getName(),
                                booking.getCheckInDate(),
                                booking.getCheckOutDate(),
                                booking.getNumberOfNights(),
                                booking.getStatus());
        }

        @Override
        public Page<BookingResponse> searchBookings(
                        BookingStatus status,
                        Long userId,
                        Long propertyId,
                        Pageable pageable) {

                Specification<Booking> specification = BookingSpecifications.hasStatus(status)
                                .and(BookingSpecifications.hasUserId(userId))
                                .and(BookingSpecifications.hasPropertyId(propertyId));

                return bookingRepository.findAll(specification, pageable)
                                .map(this::toResponse);
        }

        @Override
        @Transactional
        public BookingResponse confirmBooking(Long id) {
                Booking booking = bookingRepository.findById(id)
                                .orElseThrow(() -> new BookingNotFoundException(id));

                if (booking.getStatus() != BookingStatus.PENDING) {
                        throw new InvalidBookingStateException(
                                        "Only pending bookings can be confirmed");
                }

                booking.setStatus(BookingStatus.CONFIRMED);
                Booking saved = bookingRepository.save(booking);
                // Run the version-checked UPDATE now rather than at commit, so a
                // concurrent change fails here, before the success is logged.
                bookingRepository.flush();

                bookingMetrics.bookingConfirmed();

                log.info("Booking {} confirmed", saved.getId());

                return toResponse(saved);
        }
}
