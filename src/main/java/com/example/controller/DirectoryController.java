package com.example.controller;

import com.example.dto.PropertySummary;
import com.example.dto.UserSummary;
import com.example.repository.PropertyRepository;
import com.example.repository.UserRepository;

import org.springframework.data.domain.Sort;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Read-only lists the UI needs: guests for the user switcher and properties for the
 * property picker. Both lists are small, so they are returned whole, sorted by name.
 */
@RestController
@RequestMapping("/api")
public class DirectoryController {

    private final UserRepository userRepository;
    private final PropertyRepository propertyRepository;

    public DirectoryController(UserRepository userRepository, PropertyRepository propertyRepository) {
        this.userRepository = userRepository;
        this.propertyRepository = propertyRepository;
    }

    @GetMapping("/users")
    public List<UserSummary> listUsers() {
        return userRepository.findAll(Sort.by("name", "id")).stream()
                .map(u -> new UserSummary(u.getId(), u.getName(), u.getEmail()))
                .toList();
    }

    @GetMapping("/properties")
    public List<PropertySummary> listProperties() {
        return propertyRepository.findAll(Sort.by("name", "id")).stream()
                .map(p -> new PropertySummary(p.getId(), p.getName(), p.getLocation(), p.getNightlyRate()))
                .toList();
    }
}
