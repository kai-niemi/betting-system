package se.cloudneutral.betting.api.event;

import java.util.UUID;

import tools.jackson.databind.annotation.JsonDeserialize;

import se.cloudneutral.betting.api.http.RegistrationJourney;

public class RegistrationEvent extends OutboxEvent<RegistrationJourney> {
    public RegistrationEvent() {
    }

    public RegistrationEvent(UUID eventId, EventType eventType, RegistrationJourney payload) {
        super(eventId, eventType, payload);
    }

    @Override
    @JsonDeserialize(as = RegistrationJourney.class)
    public RegistrationJourney getPayload() {
        return super.getPayload();
    }
}
