
package com.example.repository;

import com.example.entities.Property;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PropertyRepository
        extends JpaRepository<Property, Long> {
}
