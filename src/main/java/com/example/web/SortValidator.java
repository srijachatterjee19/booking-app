package com.example.web;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import java.util.Set;

@Component
public class SortValidator {

    /**
     * Rejects any requested sort property that is not in the allowlist.
     * Matching is exact, so nested paths such as "user.email" are rejected
     * unless explicitly allowed. A malformed direction (e.g. "sort=id,sideways")
     * is parsed by Spring as an extra property, so it is rejected here too.
     */
    public void validate(Pageable pageable, Set<String> allowedFields) {
        for (Sort.Order order : pageable.getSort()) {
            if (!allowedFields.contains(order.getProperty())) {
                throw new InvalidSortFieldException(order.getProperty(), allowedFields);
            }
        }
    }
}
