package se.cloudneutral.betting.api.model;

import java.util.Locale;

import com.fasterxml.jackson.annotation.JsonValue;

//@JsonFormat(shape = JsonFormat.Shape.STRING)
public enum BetType {
    WIN,
    EACH_WAY;

    @JsonValue
    public String toJson() {
        return name().toLowerCase(Locale.ROOT);
    }
}
