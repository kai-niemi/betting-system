package se.cloudneutral.betting.customer.web.assembler;

import org.springframework.hateoas.server.RepresentationModelAssembler;
import org.springframework.hateoas.server.mvc.WebMvcLinkBuilder;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.customer.domain.Customer;
import se.cloudneutral.betting.customer.web.CustomerController;
import se.cloudneutral.betting.customer.web.ProfileController;
import se.cloudneutral.betting.customer.web.model.CustomerModel;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@Component
public class CustomerResourceAssembler implements RepresentationModelAssembler<Customer, CustomerModel> {
    @Override
    public CustomerModel toModel(Customer customer) {
        return new CustomerModel(
                customer.getId(),
                customer.getName(),
                customer.getEmail(),
                customer.getJurisdiction(),
                customer.getStatus(),
                customer.getStatusDetail(),
                customer.getSpendingBudget()
        )
                .add(WebMvcLinkBuilder.linkTo(methodOn(CustomerController.class)
                        .getCustomer(customer.getId())).withSelfRel())
                .add(ProfileController.describedBy(ProfileController.CUSTOMER));
    }
}
