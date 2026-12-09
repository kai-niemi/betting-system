package se.cloudneutral.betting.client.command;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.shell.core.command.annotation.Command;
import org.springframework.shell.core.command.annotation.Option;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import se.cloudneutral.betting.api.http.WebConstants;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.client.hypermedia.CustomerClient;
import se.cloudneutral.betting.client.hypermedia.HypermediaClient;
import se.cloudneutral.betting.client.hypermedia.Link;
import se.cloudneutral.betting.client.hypermedia.Representation;
import se.cloudneutral.betting.client.hypermedia.Response;
import se.cloudneutral.betting.client.hypermedia.Submission;
import se.cloudneutral.betting.client.hypermedia.Template;
import se.cloudneutral.betting.client.hypermedia.WageringClient;
import se.cloudneutral.betting.client.support.GenericEvent;
import se.cloudneutral.betting.client.support.Table;

@Component
public class WageringCommands extends AbstractShellCommand {
    private final WageringClient wageringClient;

    private final CustomerClient customerClient;

    private Submission lastSubmission;

    private String lastCustomerId;

    private URI lastBetLocation;

    public WageringCommands(WageringClient client, CustomerClient customerClient) {
        this.wageringClient = client;
        this.customerClient = customerClient;
    }

    @EventListener
    public void onLastCustomerEvent(GenericEvent<CustomerRegistrationEvent> event) {
        this.lastCustomerId = event.getTarget().registration().get("id").asString();
    }

    @Command(name = {"place", "bet"},
            group = CommandGroups.WAGERING,
            exitStatusExceptionMapper = "commandExceptionMapper",
            alias = "pb",
            description = "Place a bet on a random race for an approved customer, or a given race and customer "
                          + "(journey)")
    public String placeBet(@Option(longName = "resend", shortName = 'r', defaultValue = "false",
                                   description = "Resend the previous submission. Replays it under the same key, "
                                                 + "unless --key is given, which submits the same body under that key")
                           boolean resend,
                           @Option(longName = "key", shortName = 'k',
                                   description = "Idempotency key. Random if omitted, or the previous key with --resend")
                           String key,
                           @Option(longName = "customerId",
                                   description = "Customer id. The last registered customer if omitted, else a "
                                                 + "random approved one")
                           String customerId,
                           @Option(longName = "raceId",
                                   description = "Race id. The form's random race if omitted")
                           String raceId,
                           @Option(longName = "stake", shortName = 's',
                                   description = "Stake amount in the form's currency. The form's stake if omitted")
                           String stake) {
        if (resend && lastSubmission == null) {
            throw new IllegalArgumentException("No previous bet placement submission to resend");
        }
        if (resend && stake != null) {
            throw new IllegalArgumentException(
                    "--stake can't be combined with --resend, which submits the previous body");
        }
        if (resend && raceId != null) {
            throw new IllegalArgumentException(
                    "--raceId can't be combined with --resend, which submits the previous body");
        }

        final String idempotencyKey;
        if (key != null) {
            idempotencyKey = key;
        } else if (resend) {
            idempotencyKey = lastSubmission.headers().get(WebConstants.HEADER_IDEMPOTENCY_KEY);
        } else {
            idempotencyKey = UUID.randomUUID().toString();
        }

        final Response response;

        if (resend) {
            lastSubmission = Submission.of(
                    lastSubmission.template(),
                    Map.of(WebConstants.HEADER_IDEMPOTENCY_KEY, idempotencyKey),
                    lastSubmission.body()
            );

            response = wageringClient.submit(lastSubmission);
        } else {
            String betCustomerId = customerToBetFor(customerId);

            Link formLink = wageringClient.root().requiredLink(WageringLinkRelations.BET_PLACEMENT);

            // Ask for HAL-FORMS, so the form carries the templates describing how to submit it
            Representation form = wageringClient.get(formLink.toUri(), HypermediaClient.HAL_FORMS_JSON);

            // The 'bet-placement' link is the documented affordance, its template says how to use it
            Link placementLink = form.requiredLink(WageringLinkRelations.BET_PLACEMENT);

            Template template = form.requiredTemplateFor(placementLink);

            JsonNode modifiedForm = form.properties(jsonNode -> {
                ((ObjectNode) jsonNode).put("customerId", betCustomerId);
                if (raceId != null) {
                    ((ObjectNode) jsonNode).put("raceId", raceId);
                }
                if (stake != null) {
                    ObjectNode stakeNode = ((ObjectNode) jsonNode).withObjectProperty("stake");
                    // Parsed as Money, so a malformed amount fails here rather than as a 400
                    Money money = Money.of(stake, stakeNode.path("currency").asString(Money.USD.getCurrencyCode()));
                    stakeNode.put("amount", money.getAmount());
                }
            });

            lastSubmission = Submission.of(
                    template,
                    Map.of(WebConstants.HEADER_IDEMPOTENCY_KEY, idempotencyKey),
                    modifiedForm
            );

            response = wageringClient.submit(lastSubmission);
        }

        Representation bet = response.representation();
        if (response.headers().getLocation() != null) {
            lastBetLocation = response.headers().getLocation();
        }

        Table table = new Table("Property", "Value");
        table.addRow("Customer ID", bet.get("customerId").asString());
        table.addRow("Customer Name", bet.get("customerName").asString(""));
        table.addRow("Jurisdiction", bet.get("jurisdiction").asString(""));
        table.addRow("Placement Status", bet.get("placementStatus").asString());
        table.addRow("Placement Detail", bet.get("placementStatusDetail").asString(""));
        table.addRow("Settlement Status", bet.get("settlementStatus").asString());
        table.addRow("Settlement Detail", bet.get("settlementStatusDetail").asString(""));
        table.addRow("Stake", "%s %s".formatted(bet.get("stake").get("amount").asString(),
                bet.get("stake").get("currency").asString()));
        table.addRow("Bet Type", bet.get("betType").asString());

        return String.join(System.lineSeparator(),
                "%s %s".formatted(response.status(), response.headers().getFirst(HttpHeaders.LOCATION)),
                "Idempotency-Key: %s (replayed: %s)"
                        .formatted(idempotencyKey,
                                response.headers().getFirst(WebConstants.HEADER_IDEMPOTENCY_REPLAYED)),
                "", table.render());
    }

    @Command(name = {"list", "customer", "bets"},
            alias = "lb",
            group = CommandGroups.WAGERING,
            exitStatusExceptionMapper = "commandExceptionMapper",
            description = "List placed bets of a customer")
    public String listPlacedBetsByCustomer(
            @Option(longName = "limit", shortName = 'l', defaultValue = "15",
                    description = "Maximum number of bets to list")
            int limit,
            @Option(longName = "customerId",
                    description = "Customer id. The last registered customer if omitted, else all bets")
            String customerId) {
        return listPlacedBetsOf(limit, customerId != null ? customerId : lastCustomerId);
    }

    @Command(name = {"list", "all", "bets"},
            alias = "lab",
            group = CommandGroups.WAGERING,
            exitStatusExceptionMapper = "commandExceptionMapper",
            description = "List all placed bets")
    public String listPlacedBets(
            @Option(longName = "limit", shortName = 'l', defaultValue = "15",
                    description = "Maximum number of bets to list")
            int limit) {
        return listPlacedBetsOf(limit, null);
    }

    /**
     * @param customerId the customer whose bets to list, all bets if null
     */
    private String listPlacedBetsOf(int limit, String customerId) {
        // The link is templated; variables without a value are dropped, so no customer lists all bets
        URI uri = wageringClient.root().requiredLink(WageringLinkRelations.BETS)
                .expand(customerId != null ? Map.of("customerId", customerId) : Map.of());
        Representation firstPage = wageringClient.get(uri);

        List<Representation> bets = new ArrayList<>();
        Optional<Representation> page = Optional.of(firstPage);
        while (page.isPresent() && bets.size() < limit) {
            page.get().embedded(WageringLinkRelations.BETS).stream()
                    .limit(limit - bets.size())
                    .forEach(bets::add);
            page = wageringClient.followIfPresent(page.get(), CustomerLinkRelations.NEXT);
        }

        Table table = new Table("Customer ID", "Customer Name", "Jurisdiction", "Placement Status",
                "Placement Detail", "Settlement Status", "Settlement Detail", "Stake Amount", "Settled", "Payout");
        bets.forEach(customer -> table.addRow(
                customer.get("customerId").asString(),
                customer.get("customerName").asString(),
                customer.get("jurisdiction").asString(),
                customer.get("placementStatus").asString(),
                customer.get("placementStatusDetail").asString(""),
                customer.get("settlementStatus").asString(),
                customer.get("settlementStatusDetail").asString(""),
                customer.get("stake").get("amount").asString(),
                customer.get("settled").asString(),
                customer.get("payout").path("amount").asString("n/a")
        ));

        return String.join(System.lineSeparator(),
                "%n%d of %d bets".formatted(bets.size(),
                        firstPage.get("page").path("totalElements").asLong(bets.size())),
                "", table.render());
    }

    /**
     * The given customer, else the last one registered in this session, else a random approved
     * customer from the first page of the customer service's listing. The placement form's own
     * customer id is random and never exists, so it is never used.
     */
    private String customerToBetFor(String customerId) {
        if (customerId != null) {
            return customerId;
        }
        if (lastCustomerId != null) {
            return lastCustomerId;
        }
        List<Representation> customers = customerClient
                .follow(customerClient.root(), CustomerLinkRelations.CUSTOMER_COLL_REL)
                .embedded(CustomerLinkRelations.CUSTOMER_COLL_REL);
        List<String> approved = customers.stream()
                .filter(customer -> "approved".equals(customer.get("status").asString()))
                .map(customer -> customer.get("id").asString())
                .toList();
        if (approved.isEmpty()) {
            boolean pending = customers.stream()
                    .anyMatch(customer -> "pending".equals(customer.get("status").asString()));
            throw new IllegalArgumentException("No approved customer to bet for: "
                                               + (pending ? "a registration is still pending, try again in a few "
                                                            + "seconds, or " : "")
                                               + "register one first (registration), or give --customerId");
        }
        return approved.get(ThreadLocalRandom.current().nextInt(approved.size()));
    }

    @Command(name = {"settle", "races"},
            group = CommandGroups.WAGERING,
            exitStatusExceptionMapper = "commandExceptionMapper",
            alias = "srs",
            description = "Settle every race that has unsettled bets, and every approved bet on them, with one "
                          + "outcome (journey)")
    public String settleRaces(
            @Option(longName = "outcome", shortName = 'o',
                    description = "Outcome for every race, win or lose. Random if omitted")
            String outcome) {
        String settledOutcome = outcomeOf(outcome);

        Link formLink = wageringClient.root().requiredLink(WageringLinkRelations.BET_SETTLEMENT);

        // Ask for HAL-FORMS, so the form carries the templates describing how to submit it
        Representation form = wageringClient.get(formLink.toUri(), HypermediaClient.HAL_FORMS_JSON);

        // The 'bet-settlement' link is the documented affordance, its template says how to use it
        Link settlementLink = form.requiredLink(WageringLinkRelations.BET_SETTLEMENT);

        Template template = form.requiredTemplateFor(settlementLink);

        JsonNode modifiedForm = form.properties(jsonNode -> ((ObjectNode) jsonNode).put("outcome", settledOutcome));

        Response response = wageringClient.submit(Submission.of(template, modifiedForm));

        return String.join(System.lineSeparator(),
                "%s".formatted(response.status()),
                "Outcome:  %s".formatted(settledOutcome),
                "Every race with unsettled bets is settled, except races with a placement still waiting for "
                + "its replies (settle them again later); winning bets are paid by the wallet.",
                "");
    }

    /**
     * @return win or lose: the given outcome, or a random one if omitted
     */
    private static String outcomeOf(String outcome) {
        String result = outcome == null
                ? (ThreadLocalRandom.current().nextBoolean() ? "win" : "lose")
                : outcome.toLowerCase(Locale.ROOT);
        if (!result.equals("win") && !result.equals("lose")) {
            throw new IllegalArgumentException("--outcome must be win or lose, was: " + outcome);
        }
        return result;
    }

    @Command(name = {"settle", "race"},
            group = CommandGroups.WAGERING,
            exitStatusExceptionMapper = "commandExceptionMapper",
            alias = "sr",
            description = "Settle a race and every approved bet on it: the given race, or the race of the "
                          + "last placed bet (journey)")
    public String settleRace(
            @Option(longName = "raceId",
                    description = "Race id. The race of the last bet placed in this session if omitted")
            String raceId,
            @Option(longName = "outcome", shortName = 'o',
                    description = "Race outcome, win or lose. Random if omitted")
            String outcome) {
        String settledOutcome = outcomeOf(outcome);

        // Ask for HAL-FORMS, so an open race carries the template describing how to settle it
        Representation race = raceId != null
                ? wageringClient.get(wageringClient.root().requiredLink(WageringLinkRelations.RACE)
                .expand(Map.of("id", raceId)), HypermediaClient.HAL_FORMS_JSON)
                : raceOfLastBet();

        // Only an open race advertises its settlement. A race settled concurrently since this read is
        // refused by the server (409)
        Link settlementLink = race.link(WageringLinkRelations.BET_SETTLEMENT)
                .orElseThrow(() -> new IllegalArgumentException("Race %s is already settled (%s)"
                        .formatted(race.get("id").asString(), race.get("outcome").asString())));
        Template template = race.requiredTemplateFor(settlementLink);

        ObjectNode body = JsonNodeFactory.instance.objectNode().put("outcome", settledOutcome);
        Response response = wageringClient.submit(Submission.of(template, body));

        return String.join(System.lineSeparator(),
                "%s".formatted(response.status()),
                "Race ID:  %s".formatted(race.get("id").asString()),
                "Race:     %s, %s (odds %s)".formatted(race.get("track").asString(), race.get("horse").asString(),
                        race.get("odds").asString()),
                "Outcome:  %s".formatted(settledOutcome),
                "Every approved bet on the race is settled; winning bets are paid by the wallet.",
                "");
    }

    private Representation raceOfLastBet() {
        if (lastBetLocation == null) {
            throw new IllegalArgumentException("No bet placed in this session: give --raceId, or place a bet first");
        }
        Representation bet = wageringClient.get(lastBetLocation);
        return wageringClient.get(bet.requiredLink(WageringLinkRelations.RACE).toUri(),
                HypermediaClient.HAL_FORMS_JSON);
    }

    @Command(name = {"list", "races"},
            alias = "ls",
            group = CommandGroups.WAGERING,
            exitStatusExceptionMapper = "commandExceptionMapper",
            description = "List races")
    public String listRaces(
            @Option(longName = "limit", shortName = 'l', defaultValue = "15",
                    description = "Maximum number of races to list") int limit) {
        Representation firstPage = wageringClient.follow(wageringClient.root(), WageringLinkRelations.RACES);

        List<Representation> races = new ArrayList<>();
        Optional<Representation> page = Optional.of(firstPage);
        while (page.isPresent() && races.size() < limit) {
            page.get().embedded(WageringLinkRelations.RACES).stream()
                    .limit(limit - races.size())
                    .forEach(races::add);
            page = wageringClient.followIfPresent(page.get(), WageringLinkRelations.NEXT);
        }

        Table table = new Table("ID", "Track", "Horse", "Odds", "Outcome", "Bets", "Total Wager");
        races.forEach(race -> table.addRow(
                race.get("id").asString(),
                race.get("track").asString(),
                race.get("horse").asString(),
                race.get("odds").asString(),
                race.get("outcome").asString(),
                race.get("totalBets").asString(""),
                race.get("totalWager").path("amount").asString("n/a")
        ));

        return String.join(System.lineSeparator(),
                "%n%d of %d races".formatted(races.size(),
                        firstPage.get("page").path("totalElements").asLong(races.size())),
                "", table.render());
    }
}
