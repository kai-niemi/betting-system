package se.cloudneutral.betting.customer.domain;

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
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotNull;

import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.jpa.AbstractEntity;

@Entity
@Table(name = "customer")
//@Relation(itemRelation = "customer", collectionRelation = "customers")
public class Customer extends AbstractEntity<UUID> {
    @Id
    @Column(columnDefinition = "uuid", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "operator_id")
    private UUID operatorId;

    @Column(name = "email", length = 15, nullable = false, unique = true)
    private String email;

    @Column(name = "name")
    private String name;

    @Column(name = "jurisdiction")
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    private Jurisdiction jurisdiction;

    @Column(name = "status")
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.NAMED_ENUM)
    private Status status;

    @Column(name = "status_detail")
    private String statusDetail;

    @Embedded
    @AttributeOverrides({
            @AttributeOverride(name = "amount", column = @Column(name = "spending_budget_amount")),
            @AttributeOverride(name = "currency", column = @Column(name = "spending_budget_currency"))
    })
    private Money spendingBudget;

    protected Customer() {
    }

    @Override
    @NotNull
    public UUID getId() {
        return id;
    }

    public Money getSpendingBudget() {
        return spendingBudget;
    }

    public void setSpendingBudget(Money spendingBudget) {
        this.spendingBudget = spendingBudget;
    }

    public UUID getOperatorId() {
        return operatorId;
    }

    public void setOperatorId(UUID operatorId) {
        this.operatorId = operatorId;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Jurisdiction getJurisdiction() {
        return jurisdiction;
    }

    public void setJurisdiction(Jurisdiction jurisdiction) {
        this.jurisdiction = jurisdiction;
    }

    public Status getStatus() {
        return status;
    }

    public void setStatus(Status status) {
        this.status = status;
    }

    public String getStatusDetail() {
        return statusDetail;
    }

    public void setStatusDetail(String statusDetail) {
        this.statusDetail = statusDetail;
    }

    @Override
    public String toString() {
        return "Customer{" +
               "id=" + id +
               ", email='" + email + '\'' +
               ", name='" + name + '\'' +
               ", jurisdiction='" + jurisdiction + '\'' +
               ", status=" + status +
               "} " + super.toString();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private Customer instance = new Customer();

        private Builder() {
        }

        public Builder withId(UUID id) {
            instance.id = id;
            return this;
        }

        public Builder withOperatorId(UUID operatorId) {
            instance.operatorId = operatorId;
            return this;
        }

        public Builder withEmail(String email) {
            instance.email = email;
            return this;
        }

        public Builder withName(String name) {
            instance.name = name;
            return this;
        }

        public Builder withJurisdiction(Jurisdiction jurisdiction) {
            instance.jurisdiction = jurisdiction;
            return this;
        }

        public Builder withStatus(Status status) {
            instance.status = status;
            return this;
        }

        public Builder withSpendingBudget(Money spendingBudget) {
            instance.spendingBudget = spendingBudget;
            return this;
        }

        public Customer build() {
            return instance;
        }
    }
}
