package se.cloudneutral.betting.customer.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import se.cloudneutral.betting.customer.domain.Customer;

public interface CustomerRepository extends JpaRepository<Customer, UUID> {
}
