package se.cloudneutral.betting.wallet.service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.wallet.domain.CustomerAccount;
import se.cloudneutral.betting.wallet.domain.OperatorAccount;

public interface AccountService {
    CustomerAccount createCustomerAccount(CustomerAccount account);

    OperatorAccount createOperatorAccount(OperatorAccount account);

    Optional<OperatorAccount> findOperatorAccountById(UUID id);

    List<OperatorAccount> findOperatorAccountsByJurisdiction(Jurisdiction jurisdiction);

    Optional<CustomerAccount> findCustomerAccountByForeignId(UUID foreignId);
}
