
package com.example.entities;

import com.example.enums.BookingStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Version;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

@Entity
@Getter
@Setter
@NoArgsConstructor
public class Booking {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "property_id", nullable = false)
    private Property property;

    @NotNull(message = "Check-in date is required")
    @Column(nullable = false)
    @Setter(AccessLevel.NONE)
    private LocalDate checkInDate;

    @NotNull(message = "Check-out date is required")
    @Column(nullable = false)
    @Setter(AccessLevel.NONE)
    private LocalDate checkOutDate;

    // Derived from the stay dates; never set directly.
    @Min(value = 1, message = "Number of nights must be at least 1")
    @Setter(AccessLevel.NONE)
    private int numberOfNights;

    @Enumerated(EnumType.STRING)
    private BookingStatus status;

    // Optimistic locking: Hibernate adds "AND version = ?" to every UPDATE and
    // increments it, so a write based on a stale read fails instead of silently
    // overwriting a concurrent change. Managed by Hibernate; never set directly.
    @Version
    @Column(nullable = false)
    @Setter(AccessLevel.NONE)
    private Long version;

    public void setStayDates(LocalDate checkInDate, LocalDate checkOutDate) {
        if (checkInDate == null || checkOutDate == null) {
            throw new IllegalArgumentException("Check-in and check-out dates are required");
        }
        if (!checkOutDate.isAfter(checkInDate)) {
            throw new IllegalArgumentException("Check-out date must be after check-in date");
        }

        this.checkInDate = checkInDate;
        this.checkOutDate = checkOutDate;
        this.numberOfNights = (int) ChronoUnit.DAYS.between(checkInDate, checkOutDate);
    }
}
