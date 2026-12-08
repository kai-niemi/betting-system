package se.cloudneutral.betting.customer.web;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import se.cloudneutral.betting.customer.domain.Customer;
import se.cloudneutral.betting.customer.service.CustomerService;
import se.cloudneutral.betting.customer.web.assembler.CustomerResourceAssembler;
import se.cloudneutral.betting.customer.web.model.CustomerModel;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@RestController
public abstract class AbstractCustomerController {
    @Autowired
    protected CustomerService customerService;

    @Autowired
    protected CustomerResourceAssembler customerResourceAssembler;

    protected CustomerModel findCustomerModel(UUID id) {
        return customerResourceAssembler.toModel(findCustomer(id));
    }

    protected Customer findCustomer(UUID id) {
        return customerService.findById(id)
                .orElseThrow(() -> new ResponseStatusException(
                        NOT_FOUND, "No such customer: %s".formatted(id)));
    }
}
