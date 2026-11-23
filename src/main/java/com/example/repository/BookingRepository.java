
package com.example.repository;

import com.example.entities.Booking;
import com.example.enums.BookingStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

public interface BookingRepository
    extends JpaRepository<Booking, Long>, JpaSpecificationExecutor<Booking> {

  // Fetch user and property in the same query to avoid N+1 lookups when
  // mapping a page to BookingResponse. Both are to-one joins, so the page
  // is still limited in the database rather than in memory.
  @Override
  @EntityGraph(attributePaths = { "user", "property" })
  Page<Booking> findAll(Pageable pageable);

  @Override
  @EntityGraph(attributePaths = { "user", "property" })
  Page<Booking> findAll(Specification<Booking> spec, Pageable pageable);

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

  @Transactional(readOnly = true)
  @Query("""
      SELECT
          b.checkInDate AS checkInDate,
          b.checkOutDate AS checkOutDate
      FROM Booking b
      WHERE b.property.id = :propertyId
        AND b.status IN :activeStatuses
        AND b.checkInDate < :monthEnd
        AND b.checkOutDate > :monthStart
      """)
  List<BookingDateRange> findBookingDateRangesForAvailability(
      @Param("propertyId") Long propertyId,
      @Param("monthStart") LocalDate monthStart,
      @Param("monthEnd") LocalDate monthEnd,
      @Param("activeStatuses") Collection<BookingStatus> activeStatuses);
}
