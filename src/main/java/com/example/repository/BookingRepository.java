
package com.example.repository;

import com.example.entities.Booking;
import com.example.enums.BookingStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;

public interface BookingRepository
                extends JpaRepository<Booking, Long>, JpaSpecificationExecutor<Booking> {

        Page<Booking> findByStatus(
                        BookingStatus status,
                        Pageable pageable);

        Page<Booking> findByUser_Id(
                        Long userId,
                        Pageable pageable);

        Page<Booking> findByProperty_Id(
                        Long propertyId,
                        Pageable pageable);

        // Check-out is exclusive: a stay ending on the 15th does not
        // overlap a stay starting on the 15th.
        @Query("""
                        SELECT COUNT(b) > 0
                        FROM Booking b
                        WHERE b.property.id = :propertyId
                          AND b.status IN :activeStatuses
                          AND b.checkInDate < :checkOutDate
                          AND b.checkOutDate > :checkInDate
                        """)
        boolean existsOverlappingBooking(
                        @Param("propertyId") Long propertyId,
                        @Param("checkInDate") LocalDate checkInDate,
                        @Param("checkOutDate") LocalDate checkOutDate,
                        @Param("activeStatuses") Collection<BookingStatus> activeStatuses);
}
