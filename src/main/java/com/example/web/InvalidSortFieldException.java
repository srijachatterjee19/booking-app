package com.example.web;

import java.util.Collection;
import java.util.stream.Collectors;

// Invalid API query input, not a business rule, so it lives in the web
// layer rather than with the domain exceptions.
public class InvalidSortFieldException extends RuntimeException {

    public InvalidSortFieldException(String field, Collection<String> allowedFields) {
        super("Invalid sort field '" + field + "'. Allowed fields: "
                + allowedFields.stream().sorted().collect(Collectors.joining(", ")));
    }
}
