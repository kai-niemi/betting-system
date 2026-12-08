package se.cloudneutral.betting.api.event;

import java.util.UUID;

import tools.jackson.databind.annotation.JsonDeserialize;

import se.cloudneutral.betting.api.http.BetPlacementJourney;

public class BetPlacementEvent extends OutboxEvent<BetPlacementJourney> {
    public BetPlacementEvent() {
    }

    public BetPlacementEvent(UUID eventId, EventType eventType, BetPlacementJourney payload) {
        super(eventId, eventType, payload);
    }

    @Override
    @JsonDeserialize(as = BetPlacementJourney.class)
    public BetPlacementJourney getPayload() {
        return super.getPayload();
    }
}
