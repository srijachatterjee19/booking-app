
package com.example.repository;

import com.example.entities.Booking;
import com.example.enums.BookingStatus;

import org.springframework.data.jpa.domain.Specification;

public final class BookingSpecifications {

    private BookingSpecifications() {
    }

    public static Specification<Booking> hasStatus(
            BookingStatus status) {
        return (root, query, criteriaBuilder) -> status == null
                ? criteriaBuilder.conjunction()
                : criteriaBuilder.equal(
                        root.get("status"), status);
    }

    public static Specification<Booking> hasUserId(
            Long userId) {
        return (root, query, criteriaBuilder) -> userId == null
                ? criteriaBuilder.conjunction()
                : criteriaBuilder.equal(
                        root.get("user").get("id"), userId);
    }

    public static Specification<Booking> hasPropertyId(
            Long propertyId) {
        return (root, query, criteriaBuilder) -> propertyId == null
                ? criteriaBuilder.conjunction()
                : criteriaBuilder.equal(
                        root.get("property").get("id"),
                        propertyId);
    }
}
