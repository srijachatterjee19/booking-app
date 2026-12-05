package com.example;

import com.example.booking_api.BookingApiApplication;
import com.example.entities.Property;
import com.example.entities.User;
import com.example.repository.PropertyRepository;
import com.example.repository.UserRepository;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = BookingApiApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class DirectoryControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PropertyRepository propertyRepository;

    @Test
    void listsUsersForTheUserSwitcher() throws Exception {
        String email = "switcher-" + UUID.randomUUID() + "@example.com";
        User user = new User();
        user.setName("Switcher Test");
        user.setEmail(email);
        userRepository.save(user);

        mockMvc.perform(get("/api/users"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].email", hasItem(email)))
                .andExpect(jsonPath("$[*].name", hasItem("Switcher Test")));
    }

    @Test
    void listsPropertiesForThePropertyPicker() throws Exception {
        String name = "Picker Test " + UUID.randomUUID();
        Property property = new Property();
        property.setName(name);
        property.setLocation("Porto");
        property.setNightlyRate(new BigDecimal("95.00"));
        propertyRepository.save(property);

        mockMvc.perform(get("/api/properties"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", hasItem(name)))
                .andExpect(jsonPath("$[*].location", hasItem("Porto")));
    }
}
