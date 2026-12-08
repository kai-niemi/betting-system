package se.cloudneutral.betting.wallet.web;

import java.util.UUID;

import org.springframework.hateoas.CollectionModel;
import org.springframework.hateoas.EntityModel;
import org.springframework.hateoas.server.SimpleRepresentationModelAssembler;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.wallet.domain.CustomerAccount;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@Component
public class CustomerAccountResourceAssembler implements SimpleRepresentationModelAssembler<CustomerAccount> {
    @Override
    public void addLinks(EntityModel<CustomerAccount> resource) {
        CustomerAccount account = resource.getContent();
        resource.add(linkTo(methodOn(CustomerAccountController.class)
                .getCustomerAccount(account.getId())).withSelfRel());

        UUID operatorId = account.getOperatorId();
        resource.add(linkTo(methodOn(OperatorAccountController.class)
                .getOperatorAccount(operatorId))
                .withRel(LinkRelations.OPERATOR_REL)
                .withTitle("Assigned operator"));
    }

    @Override
    public void addLinks(CollectionModel<EntityModel<CustomerAccount>> resources) {
    }
}
