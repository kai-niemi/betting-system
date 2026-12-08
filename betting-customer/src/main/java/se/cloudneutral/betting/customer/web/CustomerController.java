package se.cloudneutral.betting.customer.web;

import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedResourcesAssembler;
import org.springframework.hateoas.MediaTypes;
import org.springframework.hateoas.PagedModel;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import se.cloudneutral.betting.api.http.OptionModel;
import se.cloudneutral.betting.customer.domain.Customer;
import se.cloudneutral.betting.customer.web.model.CustomerModel;

@RestController
@RequestMapping(value = "/api/customer",
        produces = {MediaTypes.HAL_JSON_VALUE, MediaTypes.HAL_FORMS_JSON_VALUE})
public class CustomerController extends AbstractCustomerController {
    @Autowired
    private PagedResourcesAssembler<Customer> customerPagedResourcesAssembler;

    @GetMapping
    public PagedModel<CustomerModel> listCustomers(@PageableDefault(size = 15) Pageable pageable) {
        Page<Customer> customerPage = customerService.findCustomers(pageable);
        return customerPagedResourcesAssembler.toModel(customerPage, customerResourceAssembler);
    }

    @GetMapping(value = "/{id}")
    public CustomerModel getCustomer(@PathVariable("id") UUID id) {
        return findCustomerModel(id);
    }

    /**
     * The customers as the possible values of an order request's customerId, for the HAL-FORMS
     * options of the order form. HAL-FORMS expects a plain array rather than a HAL collection.
     */
    @GetMapping(value = "/options", produces = MediaType.APPLICATION_JSON_VALUE)
    public List<OptionModel> customerOptions() {
        return customerService.findCustomers(Pageable.unpaged(Sort.by("name", "email")))
                .map(customer -> new OptionModel(
                        "%s<%s>".formatted(customer.getName(), customer.getEmail()),
                        customer.getId()))
                .toList();
    }
}
