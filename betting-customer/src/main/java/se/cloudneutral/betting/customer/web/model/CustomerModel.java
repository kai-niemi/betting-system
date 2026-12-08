package se.cloudneutral.betting.customer.web.model;

import java.util.UUID;

import org.springframework.hateoas.RepresentationModel;
import org.springframework.hateoas.server.core.Relation;

import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.api.model.Status;

@JsonClassDescription("A customer who can place orders.")
@Relation(collectionRelation = "customers", itemRelation = "customer")
public class CustomerModel extends RepresentationModel<CustomerModel> {
    @JsonPropertyDescription("Identifier of the customer, used to refer to them in a bet placement request.")
    private final UUID id;

    private final String name;

    private final String email;

    private final Jurisdiction jurisdiction;

    private final Status status;

    @JsonPropertyDescription("Why the registration was decided as it was, e.g. the rejecting participant's reason.")
    private final String statusDetail;

    private final Money spendingBudget;

    public CustomerModel(UUID id, String name, String email, Jurisdiction jurisdiction, Status status,
                         String statusDetail, Money spendingBudget) {
        this.id = id;
        this.name = name;
        this.email = email;
        this.jurisdiction = jurisdiction;
        this.status = status;
        this.statusDetail = statusDetail;
        this.spendingBudget = spendingBudget;
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getEmail() {
        return email;
    }

    public Jurisdiction getJurisdiction() {
        return jurisdiction;
    }

    public Status getStatus() {
        return status;
    }

    public String getStatusDetail() {
        return statusDetail;
    }

    public Money getSpendingBudget() {
        return spendingBudget;
    }
}
