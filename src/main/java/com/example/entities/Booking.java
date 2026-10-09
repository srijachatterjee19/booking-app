package com.example.entities;

import com.example.enums.BookingStatus;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

@Getter
@Setter
@ToString
@NoArgsConstructor
@AllArgsConstructor
public class Booking {

    private Long id;
    private String customerName;
    @NotBlank(message = "Property name is required")
    private String propertyName;
    @Min(value = 1, message = "numberOfNights must be at least 1")
    private int numberOfNights;
    private BookingStatus status;
}
