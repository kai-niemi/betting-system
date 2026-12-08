package se.cloudneutral.betting.api.model;

import java.util.Locale;

import com.fasterxml.jackson.annotation.JsonValue;

public enum Status {
    PENDING,
    APPROVED,
    REJECTED,
    ROLLBACK;

    @JsonValue
    public String toJson() {
        return name().toLowerCase(Locale.ROOT);
    }
}
