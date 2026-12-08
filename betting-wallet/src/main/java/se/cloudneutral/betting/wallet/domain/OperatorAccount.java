package se.cloudneutral.betting.wallet.domain;

import java.util.UUID;

import org.springframework.hateoas.server.core.Relation;

import jakarta.persistence.DiscriminatorValue;
import jakarta.persistence.Entity;

import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;

@Entity
@DiscriminatorValue("OPERATOR")
@Relation(value = "operator-account", collectionRelation = "operator-accounts")
public class OperatorAccount extends Account {
    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private final OperatorAccount instance = new OperatorAccount();

        public Builder withId(UUID accountId) {
            this.instance.id = accountId;
            return this;
        }

        public Builder withJurisdiction(Jurisdiction jurisdiction) {
            this.instance.jurisdiction = jurisdiction;
            return this;
        }

        public Builder withName(String name) {
            this.instance.name = name;
            return this;
        }

        public Builder withBalance(Money balance) {
            this.instance.balance = balance;
            return this;
        }

        public Builder withAccountType(AccountType accountType) {
            this.instance.accountType = accountType;
            return this;
        }

        public Builder withClosed(boolean closed) {
            this.instance.closed = closed;
            return this;
        }

        public Builder withAllowNegative(boolean allowNegative) {
            this.instance.allowNegative = allowNegative ? 1 : 0;
            return this;
        }

        public Builder withDescription(String description) {
            this.instance.description = description;
            return this;
        }

        public OperatorAccount build() {
            return instance;
        }
    }

    @Override
    public String toString() {
        return "OperatorAccount{" +
               "id=" + id +
               ", name='" + name + '\'' +
               ", jurisdiction='" + jurisdiction + '\'' +
               ", description='" + description + '\'' +
               ", accountType=" + accountType +
               ", balance=" + balance +
               ", closed=" + closed +
               ", allowNegative=" + allowNegative +
               "} " + super.toString();
    }
}
