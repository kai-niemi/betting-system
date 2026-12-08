package se.cloudneutral.betting.api.event;

import java.util.Locale;

import com.fasterxml.jackson.annotation.JsonValue;

public enum EventType {
    INSERT,
    UPDATE,
    UPSERT,
    DELETE;

    @JsonValue
    public String toJson() {
        return name().toLowerCase(Locale.ROOT);
    }
}
