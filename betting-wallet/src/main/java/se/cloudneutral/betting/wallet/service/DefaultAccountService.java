package se.cloudneutral.betting.wallet.service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.core.annotation.TransactionMandatory;
import se.cloudneutral.betting.wallet.domain.CustomerAccount;
import se.cloudneutral.betting.wallet.domain.OperatorAccount;
import se.cloudneutral.betting.wallet.repository.CustomerAccountRepository;
import se.cloudneutral.betting.wallet.repository.OperatorAccountRepository;

@Service
public class DefaultAccountService implements AccountService {
    @Autowired
    private CustomerAccountRepository customerAccountRepository;

    @Autowired
    private OperatorAccountRepository operatorAccountRepository;

    @Override
    @TransactionMandatory
    public CustomerAccount createCustomerAccount(CustomerAccount account) {
        // Idempotency check by foreign id (customer id)
        Optional<CustomerAccount> optional = customerAccountRepository.findByForeignId(account.getForeignId());
        return optional.orElseGet(() -> customerAccountRepository.save(account));
    }

    @Override
    @TransactionMandatory
    public OperatorAccount createOperatorAccount(OperatorAccount account) {
        return operatorAccountRepository.save(account);
    }


    @Override
    @TransactionMandatory
    public Optional<CustomerAccount> findCustomerAccountByForeignId(UUID foreignId) {
        return customerAccountRepository.findByForeignId(foreignId);
    }

    @Override
    @TransactionMandatory
    public List<OperatorAccount> findOperatorAccountsByJurisdiction(Jurisdiction jurisdiction) {
        return operatorAccountRepository.findAllAccountsByJurisdiction(jurisdiction);
    }

    @Override
    @TransactionMandatory
    public Optional<OperatorAccount> findOperatorAccountById(UUID id) {
        return operatorAccountRepository.findById(id);
    }
}
