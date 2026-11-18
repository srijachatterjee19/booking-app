package com.example.booking_api.availability;

import com.example.repository.PropertyRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.Set;

@RestController
@RequestMapping("/api/properties")
public class AvailabilityController {

    private final AvailabilityService availabilityService;
    private final PropertyRepository propertyRepository;

    public AvailabilityController(
            AvailabilityService availabilityService,
            PropertyRepository propertyRepository) {
        this.availabilityService = availabilityService;
        this.propertyRepository = propertyRepository;
    }

    @GetMapping("/{propertyId}/availability")
    public AvailabilityResponse checkAvailability(
            @PathVariable Long propertyId,
            @RequestParam LocalDate checkIn,
            @RequestParam LocalDate checkOut) {

        if (!propertyRepository.existsById(propertyId)) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Property not found"
            );
        }

        if (checkIn == null || checkOut == null
                || !checkOut.isAfter(checkIn)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Check-out date must be after check-in date"
            );
        }

        Set<LocalDate> unavailableDates =
                availabilityService.getUnavailableDates(
                        propertyId,
                        checkIn,
                        checkOut
                );

        boolean available = unavailableDates.isEmpty();

        return new AvailabilityResponse(
                propertyId,
                checkIn,
                checkOut,
                available,
                unavailableDates
        );
    }
}
