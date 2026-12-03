package com.example.dto;

/** A guest, as listed in the UI's user switcher. */
public record UserSummary(Long id, String name, String email) {
}
