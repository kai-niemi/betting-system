package se.cloudneutral.betting.wallet.web;

import org.springframework.hateoas.CollectionModel;
import org.springframework.hateoas.EntityModel;
import org.springframework.hateoas.server.SimpleRepresentationModelAssembler;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.wallet.domain.OperatorAccount;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@Component
public class OperatorAccountResourceAssembler implements SimpleRepresentationModelAssembler<OperatorAccount> {
    @Override
    public void addLinks(EntityModel<OperatorAccount> resource) {
        OperatorAccount account = resource.getContent();
        resource.add(linkTo(methodOn(OperatorAccountController.class)
                .getOperatorAccount(account.getId()))
                .withSelfRel());
    }

    @Override
    public void addLinks(CollectionModel<EntityModel<OperatorAccount>> resources) {

    }
}
