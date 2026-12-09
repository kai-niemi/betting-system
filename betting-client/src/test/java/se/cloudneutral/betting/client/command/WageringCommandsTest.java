package se.cloudneutral.betting.client.command;

import java.net.URI;
import java.util.Optional;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import tools.jackson.databind.JsonNode;

import se.cloudneutral.betting.client.hypermedia.CustomerClient;
import se.cloudneutral.betting.client.hypermedia.HypermediaClient;
import se.cloudneutral.betting.client.hypermedia.Representation;
import se.cloudneutral.betting.client.hypermedia.Response;
import se.cloudneutral.betting.client.hypermedia.Submission;
import se.cloudneutral.betting.client.hypermedia.TestRepresentations;
import se.cloudneutral.betting.client.hypermedia.WageringClient;
import se.cloudneutral.betting.client.support.GenericEvent;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("unit")
class WageringCommandsTest {
    private static final String APPROVED_CUSTOMER = "c-approved";

    /**
     * A customer client listing the given customers, as {"id": ..., "status": ...} JSON objects.
     */
    private static CustomerClient customers(String... customers) {
        Representation page = TestRepresentations.of("""
                {"_embedded": {"%s": [%s]}, "page": {"totalElements": %d}}
                """.formatted(CustomerLinkRelations.CUSTOMER_COLL_REL, String.join(",", customers), customers.length));
        CustomerClient client = mock(CustomerClient.class);
        when(client.follow(any(), eq(CustomerLinkRelations.CUSTOMER_COLL_REL))).thenReturn(page);
        return client;
    }

    private static String customer(String id, String status) {
        return """
                {"id": "%s", "status": "%s"}""".formatted(id, status);
    }

    /**
     * Commands whose customer service has one approved customer.
     */
    private static WageringCommands commands(WageringClient client) {
        return new WageringCommands(client, customers(customer(APPROVED_CUSTOMER, "approved")));
    }

    private static final String PLACED_BETS_HREF = "http://h/api/bet{?customerId}";

    /**
     * A client whose index has the templated placed-bets link, answering any listing with the given page.
     */
    private static WageringClient betsClient(Representation bets) {
        Representation root = TestRepresentations.of("""
                {"_links": {"%s": {"href": "%s", "templated": true}}}
                """.formatted(WageringLinkRelations.BETS, PLACED_BETS_HREF));
        WageringClient client = mock(WageringClient.class);
        when(client.root()).thenReturn(root);
        when(client.get(any(URI.class))).thenReturn(bets);
        when(client.followIfPresent(any(), anyString())).thenReturn(Optional.empty());
        return client;
    }

    private static WageringClient emptyBetsClient() {
        return betsClient(TestRepresentations.of("""
                {"page": {"totalElements": 0}}"""));
    }

    private static URI listedUri(WageringClient client) {
        ArgumentCaptor<URI> uri = ArgumentCaptor.forClass(URI.class);
        verify(client).get(uri.capture());
        return uri.getValue();
    }

    private static void registered(WageringCommands commands, String customerId) {
        commands.onLastCustomerEvent(GenericEvent.of(commands, new CustomerRegistrationEvent(
                TestRepresentations.of("""
                        {"id": "%s"}""".formatted(customerId)))));
    }

    @Test
    void listBetsPassesTheGivenCustomerId() {
        WageringClient client = emptyBetsClient();

        commands(client).listPlacedBetsByCustomer(15, "c-given");

        assertThat(listedUri(client)).hasToString("http://h/api/bet?customerId=c-given");
    }

    @Test
    void listBetsWithoutCustomerIdListsTheLastRegisteredCustomersBets() {
        WageringClient client = emptyBetsClient();
        WageringCommands commands = commands(client);
        registered(commands, "c-last");

        commands.listPlacedBetsByCustomer(15, null);

        assertThat(listedUri(client)).hasToString("http://h/api/bet?customerId=c-last");
    }

    @Test
    void listBetsWithoutCustomerIdOrRegistrationListsAllBets() {
        WageringClient client = emptyBetsClient();

        commands(client).listPlacedBetsByCustomer(15, null);

        assertThat(listedUri(client)).hasToString("http://h/api/bet");
    }

    @Test
    void listAllBetsIgnoresTheLastRegisteredCustomer() {
        WageringClient client = emptyBetsClient();
        WageringCommands commands = commands(client);
        registered(commands, "c-last");

        commands.listPlacedBets(15);

        assertThat(listedUri(client)).hasToString("http://h/api/bet");
    }

    @Test
    void unsettledBetWithoutPayoutIsListedAsNotApplicable() {
        // Wagering omits null properties (NON_NULL), so an unsettled bet has no payout at all
        Representation bets = TestRepresentations.of("""
                {"_embedded": {"%s": [{
                    "customerId": "c1", "customerName": "Ada", "jurisdiction": "SE",
                    "placementStatus": "approved", "stake": {"amount": "5.00", "currency": "USD"},
                    "betType": "win", "settled": false
                }]}, "page": {"totalElements": 1}}
                """.formatted(WageringLinkRelations.BETS));
        WageringClient client = betsClient(bets);

        String listing = commands(client).listPlacedBets(15);

        assertThat(listing).contains("1 of 1 bets").contains("Ada").contains("n/a");
    }

    @Test
    void placementAndSettlementDetailsAreListed() {
        Representation bets = TestRepresentations.of("""
                {"_embedded": {"%s": [
                    {"customerId": "c1", "customerName": "Ada", "jurisdiction": "SE",
                     "placementStatus": "rollback", "placementStatusDetail": "Insufficient funds: 3.00 USD",
                     "stake": {"amount": "5.00", "currency": "USD"}, "betType": "win", "settled": false},
                    {"customerId": "c2", "customerName": "Bo", "jurisdiction": "SE",
                     "placementStatus": "approved", "placementStatusDetail": "Wallet APPROVED, customer APPROVED",
                     "settlementStatus": "pending", "settlementStatusDetail": "Payout requested",
                     "stake": {"amount": "5.00", "currency": "USD"}, "betType": "win", "settled": false}
                ]}, "page": {"totalElements": 2}}
                """.formatted(WageringLinkRelations.BETS));
        WageringClient client = betsClient(bets);

        String listing = commands(client).listPlacedBets(15);

        assertThat(listing).contains("Placement Detail").contains("Settlement Detail")
                .contains("Insufficient funds: 3.00 USD").contains("Payout requested");
    }

    @Test
    void placedBetShowsItsDetails() {
        WageringClient client = placementClient();

        String output = commands(client).placeBet(false, null, null, null, null);

        // A table like the registration's. A new bet is pending, without details yet: omitted in the
        // response, printed blank (not "null"). The mocked headers carry no Location, so only the table is checked.
        String table = output.substring(output.indexOf("Property"));
        assertThat(table).contains("Placement Detail").contains("Settlement Detail").contains("12.5 USD")
                .doesNotContain("null");
    }

    /**
     * A client serving the recorded placement form (stake 5.0 USD) and answering any submission with a bet.
     */
    private static WageringClient placementClient() {
        Representation root = TestRepresentations.of("""
                {"_links": {"%s": {"href": "http://localhost:8092/api/placement"}}}
                """.formatted(WageringLinkRelations.BET_PLACEMENT));
        Representation bet = TestRepresentations.of("""
                {"customerId": "c1", "placementStatus": "pending", "stake": {"amount": 12.50, "currency": "USD"},
                 "betType": "win"}
                """);
        WageringClient client = mock(WageringClient.class);
        when(client.root()).thenReturn(root);
        when(client.get(any(URI.class), eq(HypermediaClient.HAL_FORMS_JSON)))
                .thenReturn(TestRepresentations.fixture("placement-form.json"));
        when(client.submit(any())).thenReturn(new Response(HttpStatus.CREATED, new HttpHeaders(), bet));
        return client;
    }

    private static JsonNode submittedStake(WageringClient client) {
        ArgumentCaptor<Submission> submission = ArgumentCaptor.forClass(Submission.class);
        verify(client).submit(submission.capture());
        return submission.getValue().body().path("stake");
    }

    @Test
    void stakeOptionSetsTheAmountInTheFormsCurrency() {
        WageringClient client = placementClient();

        commands(client).placeBet(false, null, null, null, "12.50");

        JsonNode stake = submittedStake(client);
        assertThat(stake.path("amount").decimalValue()).isEqualByComparingTo("12.50");
        assertThat(stake.path("currency").asString()).isEqualTo("USD");
    }

    @Test
    void withoutStakeOptionTheFormsStakeIsSubmitted() {
        WageringClient client = placementClient();

        commands(client).placeBet(false, null, null, null, null);

        assertThat(submittedStake(client).path("amount").decimalValue()).isEqualByComparingTo("5.0");
    }

    @Test
    void malformedStakeIsRefusedBeforeSubmitting() {
        WageringClient client = placementClient();

        assertThatThrownBy(() -> commands(client).placeBet(false, null, null, null, "ten"))
                .isInstanceOf(IllegalArgumentException.class);
        verify(client, never()).submit(any());
    }

    @Test
    void stakeCannotBeCombinedWithResend() {
        // A resend submits the previous body unchanged
        WageringClient client = placementClient();
        WageringCommands commands = commands(client);
        commands.placeBet(false, null, null, null, null);

        assertThatThrownBy(() -> commands.placeBet(true, null, null, null, "12.50"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("--stake");
    }

    private static JsonNode submittedBody(WageringClient client) {
        ArgumentCaptor<Submission> submission = ArgumentCaptor.forClass(Submission.class);
        verify(client).submit(submission.capture());
        return submission.getValue().body();
    }

    @Test
    void raceIdOptionSetsTheRace() {
        WageringClient client = placementClient();

        commands(client).placeBet(false, null, null, "6f1d3a52-0000-4000-8000-000000000001", null);

        assertThat(submittedBody(client).path("raceId").asString()).isEqualTo("6f1d3a52-0000-4000-8000-000000000001");
    }

    @Test
    void withoutRaceIdOptionTheFormsRaceIsSubmitted() {
        WageringClient client = placementClient();

        commands(client).placeBet(false, null, null, null, null);

        // The random race the recorded form came with
        assertThat(submittedBody(client).path("raceId").asString()).isEqualTo("96488389-8af9-4263-9230-14b505d62c15");
    }

    @Test
    void raceIdCannotBeCombinedWithResend() {
        WageringClient client = placementClient();
        WageringCommands commands = commands(client);
        commands.placeBet(false, null, null, null, null);

        assertThatThrownBy(() -> commands.placeBet(true, null, null, "6f1d3a52-0000-4000-8000-000000000001", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("--raceId");
    }

    @Test
    void withoutCustomerOrRegistrationAnApprovedCustomerIsPicked() {
        WageringClient client = placementClient();
        CustomerClient customerClient = customers(customer("c-pending", "pending"),
                customer("c-approved", "approved"), customer("c-rollback", "rollback"));

        new WageringCommands(client, customerClient).placeBet(false, null, null, null, null);

        assertThat(submittedBody(client).path("customerId").asString()).isEqualTo("c-approved");
    }

    @Test
    void withoutAnyCustomerThePlacementIsRefusedBeforeSubmitting() {
        WageringClient client = placementClient();

        assertThatThrownBy(() -> new WageringCommands(client, customers()).placeBet(false, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No approved customer")
                .hasMessageContaining("--customerId");
        verify(client, never()).submit(any());
    }

    @Test
    void withOnlyPendingCustomersTheRefusalSaysToWait() {
        WageringClient client = placementClient();

        assertThatThrownBy(() -> new WageringCommands(client, customers(customer("c-pending", "pending")))
                .placeBet(false, null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pending");
        verify(client, never()).submit(any());
    }

    @Test
    void givenCustomerIdIsUsedWithoutAskingTheCustomerService() {
        WageringClient client = placementClient();
        CustomerClient customerClient = mock(CustomerClient.class);

        new WageringCommands(client, customerClient).placeBet(false, null, "c-given", null, null);

        assertThat(submittedBody(client).path("customerId").asString()).isEqualTo("c-given");
        verifyNoInteractions(customerClient);
    }

    // --- races

    private static final String RACE_ID = "6f1d3a52-0000-4000-8000-000000000001";

    private static final URI RACE_URI = URI.create("http://h/api/race/" + RACE_ID);

    private static Representation race(boolean open) {
        String settlement = open ? """
                , "%s": {"href": "http://h/api/settlement/%s"}""".formatted(WageringLinkRelations.BET_SETTLEMENT,
                RACE_ID) : "";
        String templates = open ? """
                , "_templates": {"settleRace": {"method": "POST", "contentType": "application/json",
                   "target": "http://h/api/settlement/%s", "properties": [{"name": "outcome"}]}}""".formatted(
                RACE_ID) : "";
        return TestRepresentations.of("""
                {"id": "%s", "track": "Ascot", "horse": "Peril", "odds": 4.33, "outcome": "%s",
                 "_links": {"self": {"href": "%s"}%s}%s}
                """.formatted(RACE_ID, open ? "pending" : "win", RACE_URI, settlement, templates));
    }

    /**
     * A client whose index has the templated race link, serving the race as HAL-FORMS.
     */
    private static WageringClient raceClient(boolean open) {
        Representation root = TestRepresentations.of("""
                {"_links": {"%s": {"href": "http://h/api/race/{id}", "templated": true}}}
                """.formatted(WageringLinkRelations.RACE));
        WageringClient client = mock(WageringClient.class);
        when(client.root()).thenReturn(root);
        when(client.get(RACE_URI, HypermediaClient.HAL_FORMS_JSON)).thenReturn(race(open));
        when(client.submit(any())).thenReturn(new Response(HttpStatus.OK, new HttpHeaders(), null));
        return client;
    }

    @Test
    void settleRaceSubmitsTheOutcomeToTheRacesSettlementTemplate() {
        WageringClient client = raceClient(true);

        String output = commands(client).settleRace(RACE_ID, "WIN");

        ArgumentCaptor<Submission> submission = ArgumentCaptor.forClass(Submission.class);
        verify(client).submit(submission.capture());
        assertThat(submission.getValue().template().target()).isEqualTo("http://h/api/settlement/" + RACE_ID);
        assertThat(submission.getValue().body().path("outcome").asString()).isEqualTo("win");
        assertThat(output).contains(RACE_ID).contains("win").contains("Ascot");
    }

    @Test
    void settleRaceWithoutRaceIdSettlesTheRaceOfTheLastPlacedBet() {
        WageringClient client = raceClient(true);
        URI betUri = URI.create("http://h/api/bet/b1");
        Representation placed = TestRepresentations.of("""
                {"customerId": "c1", "placementStatus": "pending", "stake": {"amount": 5.0, "currency": "USD"},
                 "betType": "win"}
                """);
        HttpHeaders headers = new HttpHeaders();
        headers.setLocation(betUri);
        when(client.get(any(URI.class), eq(HypermediaClient.HAL_FORMS_JSON))).thenAnswer(invocation ->
                RACE_URI.equals(invocation.getArgument(0)) ? race(true)
                        : TestRepresentations.fixture("placement-form.json"));
        Representation root = TestRepresentations.of("""
                {"_links": {"%s": {"href": "http://h/api/placement"}}}
                """.formatted(WageringLinkRelations.BET_PLACEMENT));
        when(client.root()).thenReturn(root);
        when(client.submit(any())).thenReturn(new Response(HttpStatus.CREATED, headers, placed),
                new Response(HttpStatus.OK, new HttpHeaders(), null));
        when(client.get(betUri)).thenReturn(TestRepresentations.of("""
                {"customerId": "c1", "_links": {"self": {"href": "%s"}, "%s": {"href": "%s"}}}
                """.formatted(betUri, WageringLinkRelations.RACE, RACE_URI)));
        WageringCommands commands = commands(client);
        commands.placeBet(false, null, null, null, null);

        commands.settleRace(null, "lose");

        ArgumentCaptor<Submission> submissions = ArgumentCaptor.forClass(Submission.class);
        verify(client, times(2)).submit(submissions.capture());
        Submission settlement = submissions.getAllValues().get(1);
        assertThat(settlement.template().target()).isEqualTo("http://h/api/settlement/" + RACE_ID);
        assertThat(settlement.body().path("outcome").asString()).isEqualTo("lose");
    }

    @Test
    void settleRaceWithoutRaceIdOrPlacedBetIsRefused() {
        WageringClient client = raceClient(true);

        assertThatThrownBy(() -> commands(client).settleRace(null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("--raceId");
        verify(client, never()).submit(any());
    }

    @Test
    void settledRaceIsRefusedWithoutSubmitting() {
        WageringClient client = raceClient(false);

        assertThatThrownBy(() -> commands(client).settleRace(RACE_ID, "win"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already settled");
        verify(client, never()).submit(any());
    }

    @Test
    void unknownOutcomeIsRefusedBeforeSubmitting() {
        WageringClient client = raceClient(true);

        assertThatThrownBy(() -> commands(client).settleRace(RACE_ID, "draw"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("win or lose");
        verify(client, never()).submit(any());
    }

    @Test
    void racesAreListedWithTheirIds() {
        Representation races = TestRepresentations.of("""
                {"_embedded": {"%s": [
                    {"id": "%s", "track": "Ascot", "horse": "Peril", "odds": 4.33, "outcome": "pending",
                     "totalBets": 2, "totalWager": {"amount": "10.00", "currency": "USD"}}
                ]}, "page": {"totalElements": 1}}
                """.formatted(WageringLinkRelations.RACES, RACE_ID));
        WageringClient client = mock(WageringClient.class);
        when(client.follow(any(), eq(WageringLinkRelations.RACES))).thenReturn(races);
        when(client.followIfPresent(any(), anyString())).thenReturn(Optional.empty());

        String listing = commands(client).listRaces(15);

        assertThat(listing).contains("1 of 1 races").contains(RACE_ID).contains("Ascot").contains("pending");
    }

    // --- settle races (all)

    private static WageringClient settlementFormClient() {
        Representation root = TestRepresentations.of("""
                {"_links": {"%s": {"href": "http://h/api/settlement"}}}
                """.formatted(WageringLinkRelations.BET_SETTLEMENT));
        Representation form = TestRepresentations.of("""
                {"outcome": "win",
                 "_links": {"self": {"href": "http://h/api/settlement"}, "%s": {"href": "http://h/api/settlement"}},
                 "_templates": {"settleBets": {"method": "POST", "contentType": "application/json",
                   "properties": [{"name": "outcome"}]}}}
                """.formatted(WageringLinkRelations.BET_SETTLEMENT));
        WageringClient client = mock(WageringClient.class);
        when(client.root()).thenReturn(root);
        when(client.get(any(URI.class), eq(HypermediaClient.HAL_FORMS_JSON))).thenReturn(form);
        when(client.submit(any())).thenReturn(new Response(HttpStatus.OK, new HttpHeaders(), null));
        return client;
    }

    @Test
    void settleRacesSubmitsTheGivenOutcomeThroughTheSettlementForm() {
        WageringClient client = settlementFormClient();

        String output = commands(client).settleRaces("LOSE");

        ArgumentCaptor<Submission> submission = ArgumentCaptor.forClass(Submission.class);
        verify(client).submit(submission.capture());
        assertThat(submission.getValue().template().target()).isEqualTo("http://h/api/settlement");
        assertThat(submission.getValue().body().path("outcome").asString()).isEqualTo("lose");
        assertThat(output).contains("Outcome:  lose");
    }

    @Test
    void settleRacesRefusesAnUnknownOutcomeBeforeSubmitting() {
        WageringClient client = settlementFormClient();

        assertThatThrownBy(() -> commands(client).settleRaces("draw"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("win or lose");
        verify(client, never()).submit(any());
    }
}
