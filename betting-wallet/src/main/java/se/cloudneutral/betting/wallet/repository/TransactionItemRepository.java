package se.cloudneutral.betting.wallet.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import se.cloudneutral.betting.wallet.domain.TransactionItem;

public interface TransactionItemRepository extends JpaRepository<TransactionItem, TransactionItem.Id> {
}
