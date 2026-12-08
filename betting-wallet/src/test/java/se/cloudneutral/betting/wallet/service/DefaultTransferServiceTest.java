package se.cloudneutral.betting.wallet.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.wallet.domain.Account;
import se.cloudneutral.betting.wallet.domain.CustomerAccount;
import se.cloudneutral.betting.wallet.domain.OperatorAccount;
import se.cloudneutral.betting.wallet.domain.Transaction;
import se.cloudneutral.betting.wallet.domain.TransactionItem;
import se.cloudneutral.betting.wallet.repository.AccountRepository;
import se.cloudneutral.betting.wallet.repository.TransactionItemRepository;
import se.cloudneutral.betting.wallet.repository.TransactionRepository;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
class DefaultTransferServiceTest {
    private static final Jurisdiction JURISDICTION = Jurisdiction.values()[0];

    private static final LocalDate TODAY = LocalDate.of(2026, 1, 1);

    @Mock
    private AccountRepository accountRepository;

    @Mock
    private TransactionRepository transactionRepository;

    @Mock
    private TransactionItemRepository transactionItemRepository;

    private DefaultTransferService service;

    // In-memory stand-in for the transaction table behind insertIfAbsent / findById
    private final Map<UUID, Transaction> transactions = new HashMap<>();

    private final CustomerAccount customer = CustomerAccount.builder()
            .withId(UUID.randomUUID()).withName("customer").withJurisdiction(JURISDICTION)
            .withBalance(usd("100.00")).withAllowNegative(false).build();

    private final OperatorAccount operator = OperatorAccount.builder()
            .withId(UUID.randomUUID()).withName("operator").withJurisdiction(JURISDICTION)
            .withBalance(usd("0.00")).withAllowNegative(true).build();

    @BeforeEach
    void setUp() {
        service = new DefaultTransferService(accountRepository, transactionRepository, transactionItemRepository);
        lenient().when(transactionRepository.insertIfAbsent(any(), anyString(), anyString(), any(), any()))
                .thenAnswer(invocation -> {
                    UUID id = invocation.getArgument(0);
                    if (transactions.containsKey(id)) {
                        return 0;
                    }
                    transactions.put(id, Transaction.builder().withId(id)
                            .withJurisdiction(Jurisdiction.valueOf(invocation.getArgument(1)))
                            .withTransferType(invocation.getArgument(2))
                            .withBookingDate(invocation.getArgument(3))
                            .withTransferDate(invocation.getArgument(4))
                            .build());
                    return 1;
                });
        lenient().when(transactionRepository.findById(any()))
                .thenAnswer(invocation -> Optional.ofNullable(transactions.get(invocation.<UUID>getArgument(0))));
        lenient().when(accountRepository.findAllByIdForUpdate(any())).thenAnswer(invocation -> {
            Set<UUID> ids = invocation.getArgument(0);
            return List.<Account>of(customer, operator).stream().filter(a -> ids.contains(a.getId())).toList();
        });
    }

    private static Money usd(String amount) {
        return Money.of(amount, Money.USD);
    }

    private static TransferRequest.Builder request(UUID id) {
        return TransferRequest.builder()
                .withId(id)
                .withJurisdiction(JURISDICTION)
                .withTransactionType("test")
                .withBookingDate(TODAY)
                .withTransferDate(TODAY);
    }

    private TransferRequest wager(UUID id, String amount) {
        return request(id)
                .addLeg().withId(customer.getId()).withAmount(usd(amount).negate()).withNote("wager").then()
                .addLeg().withId(operator.getId()).withAmount(usd(amount)).withNote("wager").then()
                .build();
    }

    @SuppressWarnings("unchecked")
    private List<TransactionItem> savedItems() {
        ArgumentCaptor<Iterable<TransactionItem>> captor = ArgumentCaptor.forClass(Iterable.class);
        verify(transactionItemRepository).saveAll(captor.capture());
        List<TransactionItem> items = new ArrayList<>();
        captor.getValue().forEach(items::add);
        return items;
    }

    @Test
    void balancedTransferMovesFundsAndRecordsRunningBalances() {
        Transaction transaction = service.submitTransferRequest(wager(UUID.randomUUID(), "30.00"));

        assertThat(customer.getBalance()).isEqualTo(usd("70.00"));
        assertThat(operator.getBalance()).isEqualTo(usd("30.00"));

        List<TransactionItem> items = savedItems();
        assertThat(items).hasSize(2);
        assertThat(items).allSatisfy(item -> assertThat(item.getTransaction()).isSameAs(transaction));
        TransactionItem customerItem = items.stream().filter(i -> i.getAccount() == customer).findFirst().orElseThrow();
        assertThat(customerItem.getAmount()).isEqualTo(usd("-30.00"));
        assertThat(customerItem.getRunningBalance()).isEqualTo(usd("100.00")); // balance before the leg
        assertThat(transaction.getItems()).hasSize(2);
    }

    @Test
    void builderRejectsFewerThanTwoLegs() {
        TransferRequest.Builder builder = request(UUID.randomUUID())
                .addLeg().withId(customer.getId()).withAmount(usd("0.00")).withNote("leg").then();
        assertThatThrownBy(builder::build).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void serviceRejectsFewerThanTwoLegs() {
        // Only reachable when bypassing the builder, which already enforces two legs
        TransferRequest request = mock(TransferRequest.class);
        when(request.getId()).thenReturn(UUID.randomUUID());
        TransferRequest.AccountLeg leg = wager(UUID.randomUUID(), "1.00").getAccountLegs().get(0);
        when(request.getAccountLegs()).thenReturn(List.of(leg));

        assertThatThrownBy(() -> service.submitTransferRequest(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("at least two");
        verify(transactionRepository, never()).insertIfAbsent(any(), anyString(), anyString(), any(), any());
    }

    @Test
    void unbalancedSingleCurrencyIsRejected() {
        TransferRequest request = request(UUID.randomUUID())
                .addLeg().withId(customer.getId()).withAmount(usd("-30.00")).withNote("leg").then()
                .addLeg().withId(operator.getId()).withAmount(usd("29.99")).withNote("leg").then()
                .build();

        assertThatThrownBy(() -> service.submitTransferRequest(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Unbalanced");
        verify(transactionRepository, never()).insertIfAbsent(any(), anyString(), anyString(), any(), any());
        assertThat(customer.getBalance()).isEqualTo(usd("100.00"));
    }

    @Test
    void eachCurrencyMustBalanceOnItsOwn() {
        Money sek = Money.of("30.00", "SEK");
        // Sums to zero across currencies by amount (-30 USD + 30 SEK), but neither currency balances
        TransferRequest unbalanced = request(UUID.randomUUID())
                .addLeg().withId(customer.getId()).withAmount(usd("-30.00")).withNote("leg").then()
                .addLeg().withId(operator.getId()).withAmount(sek).withNote("leg").then()
                .build();
        assertThatThrownBy(() -> service.submitTransferRequest(unbalanced))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Unbalanced");

        UUID otherA = UUID.randomUUID();
        UUID otherB = UUID.randomUUID();
        // Both currencies balance: passes validation and fails only on the unknown accounts
        TransferRequest balanced = request(UUID.randomUUID())
                .addLeg().withId(customer.getId()).withAmount(usd("-30.00")).withNote("leg").then()
                .addLeg().withId(operator.getId()).withAmount(usd("30.00")).withNote("leg").then()
                .addLeg().withId(otherA).withAmount(sek.negate()).withNote("leg").then()
                .addLeg().withId(otherB).withAmount(sek).withNote("leg").then()
                .build();
        assertThatThrownBy(() -> service.submitTransferRequest(balanced))
                .isInstanceOf(NoSuchAccountException.class);
    }

    @Test
    void duplicateAccountLegsAreCoalesced() {
        TransferRequest request = request(UUID.randomUUID())
                .addLeg().withId(customer.getId()).withAmount(usd("-10.00")).withNote("first").then()
                .addLeg().withId(customer.getId()).withAmount(usd("-20.00")).withNote("second").then()
                .addLeg().withId(operator.getId()).withAmount(usd("30.00")).withNote("operator").then()
                .build();

        service.submitTransferRequest(request);

        List<TransactionItem> items = savedItems();
        assertThat(items).hasSize(2);
        TransactionItem customerItem = items.stream().filter(i -> i.getAccount() == customer).findFirst().orElseThrow();
        assertThat(customerItem.getAmount()).isEqualTo(usd("-30.00"));
        assertThat(customerItem.getNote()).isEqualTo("second"); // today: the last leg's note wins
        assertThat(customer.getBalance()).isEqualTo(usd("70.00"));
    }

    @Test
    void legsOnOneAccountOnlyAreRejected() {
        // Two legs on the same account pass the builder's two-leg check, then coalesce to one zero
        // leg (used to book a one-item transaction of zero)
        TransferRequest request = request(UUID.randomUUID())
                .addLeg().withId(customer.getId()).withAmount(usd("-10.00")).withNote("leg").then()
                .addLeg().withId(customer.getId()).withAmount(usd("10.00")).withNote("leg").then()
                .build();

        assertThatThrownBy(() -> service.submitTransferRequest(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("non-zero");
        verify(transactionRepository, never()).insertIfAbsent(any(), anyString(), anyString(), any(), any());
    }

    @Test
    void zeroLegsAreDropped() {
        UUID other = UUID.randomUUID();
        TransferRequest request = request(UUID.randomUUID())
                .addLeg().withId(customer.getId()).withAmount(usd("-10.00")).withNote("leg").then()
                .addLeg().withId(operator.getId()).withAmount(usd("10.00")).withNote("leg").then()
                .addLeg().withId(other).withAmount(usd("0.00")).withNote("nothing").then()
                .build();

        service.submitTransferRequest(request); // the unknown zero-leg account is never looked up

        assertThat(savedItems()).extracting(TransactionItem::getAccount).containsExactlyInAnyOrder(customer, operator);
    }

    @Test
    void allZeroTransferIsRejected() {
        // What a zero stake or a zero payout would submit
        TransferRequest request = request(UUID.randomUUID())
                .addLeg().withId(customer.getId()).withAmount(usd("0.00")).withNote("leg").then()
                .addLeg().withId(operator.getId()).withAmount(usd("0.00")).withNote("leg").then()
                .build();

        assertThatThrownBy(() -> service.submitTransferRequest(request))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void existingTransactionShortCircuitsWithoutAccountUpdates() {
        Transaction existing = new Transaction();
        UUID id = UUID.randomUUID();
        when(transactionRepository.findById(id)).thenReturn(Optional.of(existing));

        assertThat(service.submitTransferRequest(wager(id, "30.00"))).isSameAs(existing);

        verify(transactionRepository, never()).insertIfAbsent(any(), anyString(), anyString(), any(), any());
        verifyNoInteractions(accountRepository, transactionItemRepository);
        assertThat(customer.getBalance()).isEqualTo(usd("100.00"));
    }

    @Test
    void savedTransactionCarriesTheRequestId() {
        // The idempotency lookup is findById(request.getId()), so the stored transaction must use that id
        UUID requestId = UUID.randomUUID();

        Transaction transaction = service.submitTransferRequest(wager(requestId, "30.00"));

        assertThat(transaction.getId()).isEqualTo(requestId);
        verify(transactionRepository).insertIfAbsent(eq(requestId), eq(JURISDICTION.name()), eq("test"), eq(TODAY),
                eq(TODAY));
    }

    @Test
    void redeliveredRequestIsBookedOnce() {
        UUID requestId = UUID.randomUUID();

        Transaction first = service.submitTransferRequest(wager(requestId, "30.00"));
        Transaction second = service.submitTransferRequest(wager(requestId, "30.00"));

        assertThat(second).isSameAs(first);
        assertThat(customer.getBalance()).isEqualTo(usd("70.00"));
        verify(transactionItemRepository).saveAll(anyIterable());
    }

    @Test
    void concurrentDeliveryThatLosesTheInsertReturnsTheExistingTransaction() {
        // Both deliveries saw no transaction; the other one inserted first. ON CONFLICT DO NOTHING makes
        // this insert a no-op (0 rows) instead of a 23505 that would abort the surrounding transaction.
        UUID requestId = UUID.randomUUID();
        Transaction existing = Transaction.builder().withId(requestId).withJurisdiction(JURISDICTION)
                .withTransferType("test").withBookingDate(TODAY).withTransferDate(TODAY).build();
        doReturn(Optional.empty(), Optional.of(existing)).when(transactionRepository).findById(requestId);
        doReturn(0).when(transactionRepository).insertIfAbsent(eq(requestId), anyString(), anyString(), any(), any());

        assertThat(service.submitTransferRequest(wager(requestId, "30.00"))).isSameAs(existing);

        verifyNoInteractions(accountRepository, transactionItemRepository);
        assertThat(customer.getBalance()).isEqualTo(usd("100.00"));
    }

    @Test
    void requestWithoutIdIsRejected() {
        assertThatThrownBy(() -> service.submitTransferRequest(wager(null, "30.00")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("idempotency key");
    }

    @Test
    void missingAccountIsRejected() {
        TransferRequest request = request(UUID.randomUUID())
                .addLeg().withId(customer.getId()).withAmount(usd("-30.00")).withNote("leg").then()
                .addLeg().withId(UUID.randomUUID()).withAmount(usd("30.00")).withNote("leg").then()
                .build();

        assertThatThrownBy(() -> service.submitTransferRequest(request))
                .isInstanceOf(NoSuchAccountException.class);
        verify(transactionItemRepository, never()).saveAll(anyIterable());
    }

    @Test
    void overdraftOnNonNegativeAccountIsRejected() {
        assertThatThrownBy(() -> service.submitTransferRequest(wager(UUID.randomUUID(), "100.01")))
                .isInstanceOf(NegativeBalanceException.class);
        verify(transactionItemRepository, never()).saveAll(anyIterable());
    }

    @Test
    void legWithoutNoteFailsInCoalesce() {
        // Pins today's behaviour: legs are held in a Spring Data Pair, which rejects a null note.
        // All saga callers set a note, so this only matters for other callers.
        TransferRequest request = request(UUID.randomUUID())
                .addLeg().withId(customer.getId()).withAmount(usd("-1.00")).then()
                .addLeg().withId(operator.getId()).withAmount(usd("1.00")).then()
                .build();
        assertThatThrownBy(() -> service.submitTransferRequest(request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be null");
    }

    @Test
    void accountAddAmount() {
        customer.addAmount(usd("-100.00")); // down to exactly zero is allowed
        assertThat(customer.getBalance()).isEqualTo(usd("0.00"));
        assertThatThrownBy(() -> customer.addAmount(usd("-0.01"))).isInstanceOf(NegativeBalanceException.class);
        assertThat(customer.getBalance()).isEqualTo(usd("0.00"));

        operator.addAmount(usd("-50.00")); // allowNegative
        assertThat(operator.getBalance()).isEqualTo(usd("-50.00"));
    }

}
