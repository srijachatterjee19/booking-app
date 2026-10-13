
package com.example.dto;

import com.example.enums.BookingStatus;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class BookingResponse {

    private Long id;
    private String customerName;
    private String propertyName;
    private int numberOfNights;
    private BookingStatus status;
}
