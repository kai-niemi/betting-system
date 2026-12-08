package se.cloudneutral.betting.wagering.domain;

import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.AttributeOverride;
import jakarta.persistence.AttributeOverrides;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import se.cloudneutral.betting.api.model.BetType;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.jpa.AbstractAuditedEntity;

@Entity
@Table(name = "bet")
//@Relation(value = "bet", collectionRelation = "bets")
public class Bet extends AbstractAuditedEntity<UUID> {
    @Id
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "race_id", referencedColumnName = "id", nullable = false)
    private Race race;

    @Column(name = "customer_id", nullable = false)
    private UUID customerId;

    @Column(name = "customer_name")
    private String customerName;

    @Column
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    private Jurisdiction jurisdiction;

    @Column(name = "placement_status", nullable = false)
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    private Status placementStatus;

    @Column(name = "settlement_status", nullable = false)
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    private Status settlementStatus;

    @Column(name = "placement_status_detail")
    private String placementStatusDetail;

    @Column(name = "settlement_status_detail")
    private String settlementStatusDetail;

    @Embedded
    @AttributeOverrides({
            @AttributeOverride(name = "amount", column = @Column(name = "stake")),
            @AttributeOverride(name = "currency", column = @Column(name = "stake_currency"))
    })
    private Money stake;

    @Column(name = "bet_type", nullable = false)
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    private BetType betType;

    @Column(nullable = false)
    private boolean settled;

    @Embedded
    @AttributeOverrides({
            @AttributeOverride(name = "amount", column = @Column(name = "payout")),
            @AttributeOverride(name = "currency", column = @Column(name = "payout_currency"))
    })
    private Money payout;

    @Override
    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public Jurisdiction getJurisdiction() {
        return jurisdiction;
    }

    public void setJurisdiction(Jurisdiction jurisdiction) {
        this.jurisdiction = jurisdiction;
    }

    public Race getRace() {
        return race;
    }

    public void setRace(Race race) {
        this.race = race;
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

    public Status getPlacementStatus() {
        return placementStatus;
    }

    public void setPlacementStatus(Status status) {
        this.placementStatus = status;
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

    public BetType getBetType() {
        return betType;
    }

    public void setBetType(BetType betType) {
        this.betType = betType;
    }

    public boolean isSettled() {
        return settled;
    }

    public void setSettled(boolean settled) {
        this.settled = settled;
    }

    public Money getPayout() {
        return payout;
    }

    public void setPayout(Money payout) {
        this.payout = payout;
    }
}
