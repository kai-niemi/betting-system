package se.cloudneutral.betting.wallet.service;

import java.util.Optional;
import java.util.UUID;

import se.cloudneutral.betting.wallet.domain.Transaction;

public interface TransferService {
    Transaction submitTransferRequest(TransferRequest transferRequest);

    /**
     * Whether a transaction with this id has been booked. Compensations use it as the participant's
     * own record of whether the forward step ran.
     */
    boolean isBooked(UUID transactionId);

    /**
     * The booked transaction with this id, if any. Forward steps use it to answer a redelivery from the
     * ledger when the transaction's type tells them it is their own.
     */
    Optional<Transaction> findTransaction(UUID transactionId);
}
