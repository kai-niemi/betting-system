package se.cloudneutral.betting.wallet.web;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedResourcesAssembler;
import org.springframework.hateoas.EntityModel;
import org.springframework.hateoas.PagedModel;
import org.springframework.http.HttpEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import se.cloudneutral.betting.core.annotation.TransactionBoundary;
import se.cloudneutral.betting.wallet.domain.OperatorAccount;
import se.cloudneutral.betting.wallet.repository.OperatorAccountRepository;
import se.cloudneutral.betting.wallet.service.NoSuchAccountException;

@RestController
@RequestMapping(path = "/api/account/operator")
public class OperatorAccountController {
    @Autowired
    private OperatorAccountRepository operatorAccountRepository;

    @Autowired
    private OperatorAccountResourceAssembler operatorAccountResourceAssembler;

    @Autowired
    private PagedResourcesAssembler<OperatorAccount> operatorAccountPagedResourcesAssembler;

    @GetMapping
    @TransactionBoundary
    public HttpEntity<PagedModel<EntityModel<OperatorAccount>>> findOperatorAccounts(
            @PageableDefault(size = 15) Pageable page) {
        Page<OperatorAccount> accountPage = operatorAccountRepository.findAllByRandom(page);
        return ResponseEntity.ok(operatorAccountPagedResourcesAssembler
                .toModel(accountPage, operatorAccountResourceAssembler));
    }

    @GetMapping(value = "/{id}")
    @TransactionBoundary
    public HttpEntity<EntityModel<OperatorAccount>> getOperatorAccount(@PathVariable("id") UUID id) {
        return ResponseEntity.ok(operatorAccountResourceAssembler.toModel(
                operatorAccountRepository.findById(id)
                        .orElseThrow(() -> new NoSuchAccountException(id))));
    }
}

