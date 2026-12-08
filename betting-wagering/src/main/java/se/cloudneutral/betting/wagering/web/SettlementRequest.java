package se.cloudneutral.betting.wagering.web;

import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import jakarta.validation.constraints.NotNull;

import se.cloudneutral.betting.api.model.Outcome;

@JsonClassDescription("A request to place a bet.")
@JsonIgnoreProperties(ignoreUnknown = true)
public record SettlementRequest(
        @JsonPropertyDescription("Outcome of the race(s).")
        @NotNull
        Outcome outcome
) {
}
