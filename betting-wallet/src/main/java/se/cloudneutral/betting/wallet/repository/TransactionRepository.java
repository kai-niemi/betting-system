package se.cloudneutral.betting.wallet.repository;

import java.time.LocalDate;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import se.cloudneutral.betting.wallet.domain.Transaction;

public interface TransactionRepository extends JpaRepository<Transaction, UUID> {
    /**
     * Inserts the transaction header unless one with the same id exists. A concurrent insert of the
     * same id waits for the other transaction and then inserts nothing, instead of failing with a
     * duplicate key (23505) that would abort the surrounding transaction.
     *
     * @return 1 if inserted, 0 if a transaction with this id already exists
     */
    @Modifying
    @Query(value = "INSERT INTO transaction (id, jurisdiction, transaction_type, booking_date, transfer_date) "
                   + "VALUES (:id, :jurisdiction, :transactionType, :bookingDate, :transferDate) "
                   + "ON CONFLICT (id) DO NOTHING",
            nativeQuery = true)
    int insertIfAbsent(@Param("id") UUID id,
                       @Param("jurisdiction") String jurisdiction,
                       @Param("transactionType") String transactionType,
                       @Param("bookingDate") LocalDate bookingDate,
                       @Param("transferDate") LocalDate transferDate);
}
