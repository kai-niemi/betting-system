package se.cloudneutral.betting.customer.service;

import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import se.cloudneutral.betting.core.annotation.TransactionRequired;
import se.cloudneutral.betting.customer.domain.Customer;
import se.cloudneutral.betting.customer.repository.CustomerRepository;

@Service
public class CustomerService {
    @Autowired
    private CustomerRepository customerRepository;

    @TransactionRequired
    public Page<Customer> findCustomers(Pageable pageable) {
        return customerRepository.findAll(pageable);
    }

    @TransactionRequired
    public Optional<Customer> findById(UUID id) {
        return customerRepository.findById(id);
    }
}
