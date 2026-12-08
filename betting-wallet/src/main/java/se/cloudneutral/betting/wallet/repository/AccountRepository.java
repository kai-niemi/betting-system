package se.cloudneutral.betting.wallet.repository;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import jakarta.persistence.LockModeType;

import se.cloudneutral.betting.wallet.domain.Account;

@Repository
public interface AccountRepository extends JpaRepository<Account, UUID> {
    @Query(value = "select a "
                   + "from Account a "
                   + "where a.id in (?1)")
    // FOR UPDATE: PESSIMISTIC_READ renders as FOR SHARE, which takes no lock under SERIALIZABLE
    // unless enable_shared_locking_for_serializable is on, so concurrent transfers on one account
    // collided (40001) and retried instead of queueing
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<Account> findAllByIdForUpdate(Set<UUID> ids);
}
