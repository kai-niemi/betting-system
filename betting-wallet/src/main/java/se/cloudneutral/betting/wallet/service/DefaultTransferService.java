package se.cloudneutral.betting.wallet.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.util.Pair;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.core.annotation.TransactionMandatory;
import se.cloudneutral.betting.wallet.domain.Account;
import se.cloudneutral.betting.wallet.domain.Transaction;
import se.cloudneutral.betting.wallet.domain.TransactionItem;
import se.cloudneutral.betting.wallet.repository.AccountRepository;
import se.cloudneutral.betting.wallet.repository.TransactionItemRepository;
import se.cloudneutral.betting.wallet.repository.TransactionRepository;

@Service
public class DefaultTransferService implements TransferService {
    private final AccountRepository accountRepository;

    private final TransactionRepository transactionRepository;

    private final TransactionItemRepository transactionItemRepository;

    public DefaultTransferService(AccountRepository accountRepository,
                                  TransactionRepository transactionRepository,
                                  TransactionItemRepository transactionItemRepository) {
        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
        this.transactionItemRepository = transactionItemRepository;
    }

    @Override
    @TransactionMandatory
    public boolean isBooked(UUID transactionId) {
        return transactionRepository.existsById(transactionId);
    }

    @Override
    @TransactionMandatory
    public Optional<Transaction> findTransaction(UUID transactionId) {
        return transactionRepository.findById(transactionId);
    }

    @Override
    @TransactionMandatory
    public Transaction submitTransferRequest(TransferRequest request) {
        Assert.notNull(request.getId(), "Transfer request id (idempotency key) is null");

        // Idempotency check: the transaction id is the request id
        Optional<Transaction> transactionCheck = transactionRepository.findById(request.getId());
        if (transactionCheck.isPresent()) {
            return transactionCheck.get();
        }

        if (request.getAccountLegs().size() < 2) {
            throw new BadRequestException("Must have at least two account legs");
        }

        // Coalesce multi-legged transactions
        final Map<UUID, Pair<Money, String>> legs = coalesce(request);

        // A leg that coalesces to zero moves nothing: drop it rather than book a zero item
        legs.values().removeIf(leg -> leg.getFirst().getAmount().signum() == 0);
        if (legs.size() < 2) {
            throw new BadRequestException("Must have at least two non-zero account legs after coalescing");
        }

        final int inserted = transactionRepository.insertIfAbsent(
                request.getId(),
                request.getJurisdiction().name(),
                request.getTransactionType(),
                request.getBookingDate(),
                request.getTransferDate());

        if (inserted == 0) {
            // A concurrent delivery of the same request booked it first: already booked, not an error
            return transactionRepository.findById(request.getId())
                    .orElseThrow(() -> new IllegalStateException(
                            "Transaction not found after conflicting insert: " + request.getId()));
        }

        final Transaction transaction = transactionRepository.findById(request.getId())
                .orElseThrow(() -> new IllegalStateException("Transaction not found after insert: " + request.getId()));

        final List<TransactionItem> transactionItems = new ArrayList<>();

        // Lookup accounts with pessimistic locks
        final List<Account> accounts = accountRepository.findAllByIdForUpdate(legs.keySet());

        legs.forEach((accountId, value) -> {
            Account account = accounts.stream()
                    .filter(a -> Objects.equals(a.getId(), accountId))
                    .findFirst()
                    .orElseThrow(() -> new NoSuchAccountException(accountId));

            final Money amount = value.getFirst();

            transactionItems.add(TransactionItem.builder()
                    .withTransaction(transaction)
                    .withAccount(account)
                    .withRunningBalance(account.getBalance())
                    .withAmount(amount)
                    .withNote(value.getSecond())
                    .withJurisdiction(request.getJurisdiction())
                    .build());

            account.addAmount(amount);
        });

        transaction.addItems(transactionItems);

        transactionItemRepository.saveAll(transactionItems);

        return transaction;
    }

    private Map<UUID, Pair<Money, String>> coalesce(TransferRequest request) {
        final Map<UUID, Pair<Money, String>> legs = new HashMap<>();
        final Map<Currency, BigDecimal> amounts = new HashMap<>();

        // Compact accounts and verify that the total balance for the legs with the same currency is zero
        request.getAccountLegs().forEach(leg -> {
            legs.compute(leg.getId(),
                    (key, amount) -> (amount == null)
                            ? Pair.of(leg.getAmount(), leg.getNote())
                            : Pair.of(amount.getFirst().plus(leg.getAmount()), leg.getNote()));
            amounts.compute(leg.getAmount().getCurrency(),
                    (currency, amount) -> (amount == null)
                            ? leg.getAmount().getAmount() : leg.getAmount().getAmount().add(amount));
        });

        // The sum of debits for all accounts must equal the corresponding sum of credits (per currency)
        amounts.forEach((key, value) -> {
            if (value.compareTo(BigDecimal.ZERO) != 0) {
                throw new BadRequestException("Unbalanced transaction: currency ["
                                              + key + "], amount sum [" + value + "]");
            }
        });

        return legs;
    }
}
