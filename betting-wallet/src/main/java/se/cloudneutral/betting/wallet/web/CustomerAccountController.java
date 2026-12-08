package se.cloudneutral.betting.wallet.web;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedResourcesAssembler;
import org.springframework.hateoas.EntityModel;
import org.springframework.hateoas.PagedModel;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import se.cloudneutral.betting.core.annotation.TransactionBoundary;
import se.cloudneutral.betting.wallet.domain.CustomerAccount;
import se.cloudneutral.betting.wallet.repository.CustomerAccountRepository;
import se.cloudneutral.betting.wallet.service.NoSuchAccountException;

@RestController
@RequestMapping(path = "/api/account/customer")
public class CustomerAccountController {
    @Autowired
    private CustomerAccountRepository customerAccountRepository;

    @Autowired
    private CustomerAccountResourceAssembler customerAccountResourceAssembler;

    @Autowired
    private PagedResourcesAssembler<CustomerAccount> customerAccountPagedResourcesAssembler;

    @GetMapping
    @TransactionBoundary(readOnly = true)
    public PagedModel<EntityModel<CustomerAccount>> findCustomerAccounts(
            @PageableDefault(size = 15) Pageable page) {
        Page<CustomerAccount> customerAccounts = customerAccountRepository.findAll(page);
        return customerAccountPagedResourcesAssembler
                .toModel(customerAccounts, customerAccountResourceAssembler);
    }

    @GetMapping(value = "/{id}")
    @TransactionBoundary(readOnly = true)
    public EntityModel<CustomerAccount> getCustomerAccount(@PathVariable("id") UUID id) {
        return customerAccountResourceAssembler.toModel(
                customerAccountRepository.findById(id).orElseThrow(() -> new NoSuchAccountException(id)));
    }
}
