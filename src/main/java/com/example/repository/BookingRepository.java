
package com.example.repository;

import com.example.entities.Booking;
import com.example.enums.BookingStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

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
}
