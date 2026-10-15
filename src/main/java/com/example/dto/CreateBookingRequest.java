
package com.example.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class CreateBookingRequest {

    @NotNull(message = "User ID is required")
    @Min(value = 1, message = "User ID must be positive")
    private Long userId;

    @NotNull(message = "Property ID is required")
    @Min(value = 1, message = "Property ID must be positive")
    private Long propertyId;

    @Min(value = 1, message = "Number of nights must be at least 1")
    private int numberOfNights;
}
