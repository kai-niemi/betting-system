package se.cloudneutral.betting.api.http;

import java.util.UUID;

import se.cloudneutral.betting.api.model.BetType;
import se.cloudneutral.betting.api.model.Money;

/**
 * DTO representing the state of a customer bet placement journey (Saga).
 */
public class BetPlacementJourney extends AbstractJourney {
    private UUID customerId;

    private String customerName;

    private UUID raceId;

    private Money stake;

    private BetType betType = BetType.WIN;

    public String getCustomerName() {
        return customerName;
    }

    public void setCustomerName(String customerName) {
        this.customerName = customerName;
    }

    public BetType getBetType() {
        return betType;
    }

    public void setBetType(BetType betType) {
        this.betType = betType;
    }

    public UUID getRaceId() {
        return raceId;
    }

    public void setRaceId(UUID raceId) {
        this.raceId = raceId;
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public void setCustomerId(UUID customerId) {
        this.customerId = customerId;
    }

    public Money getStake() {
        return stake;
    }

    public void setStake(Money stake) {
        this.stake = stake;
    }

    @Override
    public String toString() {
        return "BetPlacement{" +
               "customerId=" + customerId +
               ", customerName='" + customerName + '\'' +
               ", raceId=" + raceId +
               ", stake=" + stake +
               ", betType=" + betType +
               "} " + super.toString();
    }
}
