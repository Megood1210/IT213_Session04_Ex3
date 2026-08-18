package com.bai3.incident;

import java.util.Arrays;
import java.util.Locale;

public enum IncidentUrgency {
    LOW,
    MEDIUM,
    HIGH,
    CRITICAL;

    public static IncidentUrgency from(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Urgency is required and must be one of LOW, MEDIUM, HIGH, CRITICAL.");
        }

        try {
            return IncidentUrgency.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "Invalid urgency '%s'. Allowed values: %s".formatted(value, Arrays.toString(values())),
                    ex
            );
        }
    }
}

