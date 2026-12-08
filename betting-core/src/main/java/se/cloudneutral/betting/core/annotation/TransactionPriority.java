package se.cloudneutral.betting.core.annotation;

import java.util.Locale;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Enumeration of transaction priorities.
 */
public enum TransactionPriority {
    NORMAL,
    LOW,
    HIGH;

    @JsonValue
    public String toJson() {
        return name().toLowerCase(Locale.ROOT);
    }
}
