package se.cloudneutral.betting.wagering.web.model;

import java.util.UUID;

import org.springframework.hateoas.RepresentationModel;
import org.springframework.hateoas.server.core.Relation;

import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import se.cloudneutral.betting.api.model.BetType;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;

@JsonClassDescription("A placed bet. It has no identifier property: the target of its self link is its identity.")
@Relation(value = "bet", collectionRelation = "bets")
@JsonPropertyOrder({"links"})
@JsonInclude(JsonInclude.Include.NON_NULL)
public class BetModel extends RepresentationModel<BetModel> {
    @JsonPropertyDescription("Identifier of the customer that placed the bet.")
    private UUID customerId;

    @JsonPropertyDescription("Name of the customer that placed the bet.")
    private String customerName;

    @JsonPropertyDescription("Customer and operator jurisdiction.")
    private Jurisdiction jurisdiction;

    @JsonPropertyDescription("Where the bet is in its placement lifecycle. The transitions available in "
                             + "the current state are advertised on the bet model as links and HAL-FORMS templates.")
    private Status placementStatus;

    @JsonPropertyDescription("Where the bet is in its settlement lifecycle. The transitions available in "
                             + "the current state are advertised on the bet model as links and HAL-FORMS templates.")
    private Status settlementStatus;

    @JsonPropertyDescription("Why the placement was decided as it was, e.g. the rejecting participant's reason.")
    private String placementStatusDetail;

    @JsonPropertyDescription("Latest settlement step, e.g. payout requested, re-sent or the wallet's reply.")
    private String settlementStatusDetail;

    @JsonPropertyDescription("The bet stake in a monetary unit.")
    private Money stake;

    @JsonPropertyDescription("The type of the bet.")
    private BetType betType;

    @JsonPropertyDescription("Indicator if the bet has been finally settled.")
    private boolean settled;

    @JsonPropertyDescription("Potential bet payout after settlement.")
    private Money payout;

    public BetType getBetType() {
        return betType;
    }

    public void setBetType(BetType betType) {
        this.betType = betType;
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public void setCustomerId(UUID customerId) {
        this.customerId = customerId;
    }

    public String getCustomerName() {
        return customerName;
    }

    public void setCustomerName(String customerName) {
        this.customerName = customerName;
    }

    public Jurisdiction getJurisdiction() {
        return jurisdiction;
    }

    public void setJurisdiction(Jurisdiction jurisdiction) {
        this.jurisdiction = jurisdiction;
    }

    public Money getPayout() {
        return payout;
    }

    public void setPayout(Money payout) {
        this.payout = payout;
    }

    public Status getPlacementStatus() {
        return placementStatus;
    }

    public void setPlacementStatus(Status placementStatus) {
        this.placementStatus = placementStatus;
    }

    public boolean isSettled() {
        return settled;
    }

    public void setSettled(boolean settled) {
        this.settled = settled;
    }

    public Status getSettlementStatus() {
        return settlementStatus;
    }

    public void setSettlementStatus(Status settlementStatus) {
        this.settlementStatus = settlementStatus;
    }

    public String getPlacementStatusDetail() {
        return placementStatusDetail;
    }

    public void setPlacementStatusDetail(String placementStatusDetail) {
        this.placementStatusDetail = placementStatusDetail;
    }

    public String getSettlementStatusDetail() {
        return settlementStatusDetail;
    }

    public void setSettlementStatusDetail(String settlementStatusDetail) {
        this.settlementStatusDetail = settlementStatusDetail;
    }

    public Money getStake() {
        return stake;
    }

    public void setStake(Money stake) {
        this.stake = stake;
    }
}
