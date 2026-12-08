package se.cloudneutral.betting.wagering.web;

import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import jakarta.validation.constraints.NotNull;

import se.cloudneutral.betting.api.model.BetType;
import se.cloudneutral.betting.api.model.Money;

@JsonClassDescription("A request to place a bet.")
@JsonIgnoreProperties(ignoreUnknown = true)
public record PlacementRequest(
        @JsonPropertyDescription("Identifier of the customer.")
        @NotNull
        UUID customerId,

        @JsonPropertyDescription("Identifier of the race.")
        @NotNull
        UUID raceId,

        @JsonPropertyDescription("Betting stake of the customer.")
        @NotNull
        Money stake,

        @JsonPropertyDescription("Betting type.")
        @NotNull
        BetType betType) {
}
