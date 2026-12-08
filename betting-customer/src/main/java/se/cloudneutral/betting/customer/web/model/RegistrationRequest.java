package se.cloudneutral.betting.customer.web.model;

import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import se.cloudneutral.betting.api.model.Jurisdiction;

@JsonClassDescription("A request to register a customer.")
@JsonIgnoreProperties(ignoreUnknown = true)
public record RegistrationRequest(
        @JsonPropertyDescription("Identifier of the operator.")
        @NotNull
        UUID operatorId,

        @JsonPropertyDescription("Unique identifier in form of email.")
        @NotBlank
        @Email
        String email,

        @JsonPropertyDescription("Customer's full name.")
        @NotBlank
        String name,

        @JsonPropertyDescription("Jurisdiction for customer.")
        @NotNull
        Jurisdiction jurisdiction) {
}
