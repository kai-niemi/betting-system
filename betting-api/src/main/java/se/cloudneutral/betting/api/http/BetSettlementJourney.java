package se.cloudneutral.betting.api.http;

import java.util.UUID;

import se.cloudneutral.betting.api.model.Money;

/**
 * DTO representing the state of a customer bet settlement journey (Saga).
 */
public class BetSettlementJourney extends AbstractJourney {
    private UUID customerId;

    private Money payout;

    public UUID getCustomerId() {
        return customerId;
    }

    public void setCustomerId(UUID customerId) {
        this.customerId = customerId;
    }

    public Money getPayout() {
        return payout;
    }

    public void setPayout(Money payout) {
        this.payout = payout;
    }

    @Override
    public String toString() {
        return "BetSettlement{" +
               "customerId=" + customerId +
               ", payout=" + payout +
               "} " + super.toString();
    }
}
