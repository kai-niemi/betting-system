package se.cloudneutral.betting.api.event;

import java.util.UUID;

import tools.jackson.databind.annotation.JsonDeserialize;

import se.cloudneutral.betting.api.http.BetSettlementJourney;

public class BetSettlementEvent extends OutboxEvent<BetSettlementJourney> {
    public BetSettlementEvent() {
    }

    public BetSettlementEvent(UUID eventId, EventType eventType, BetSettlementJourney payload) {
        super(eventId, eventType, payload);
    }

    @Override
    @JsonDeserialize(as = BetSettlementJourney.class)
    public BetSettlementJourney getPayload() {
        return super.getPayload();
    }
}
