package se.cloudneutral.betting.client.command;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.shell.core.command.annotation.Command;
import org.springframework.shell.core.command.annotation.Option;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import se.cloudneutral.betting.api.http.WebConstants;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.client.hypermedia.CustomerClient;
import se.cloudneutral.betting.client.hypermedia.HypermediaClient;
import se.cloudneutral.betting.client.hypermedia.Link;
import se.cloudneutral.betting.client.hypermedia.Representation;
import se.cloudneutral.betting.client.hypermedia.Response;
import se.cloudneutral.betting.client.hypermedia.Submission;
import se.cloudneutral.betting.client.hypermedia.Template;
import se.cloudneutral.betting.client.support.JurisdictionCompletionProvider;
import se.cloudneutral.betting.client.support.Table;

@Component
public class CustomerCommands extends AbstractShellCommand {
    private final CustomerClient customerClient;

    private Submission lastSubmission;

    public CustomerCommands(CustomerClient client) {
        this.customerClient = client;
    }

    @Command(name = {"register"},
            alias = "r",
            group = CommandGroups.CUSTOMER,
            exitStatusExceptionMapper = "commandExceptionMapper",
            description = "Register a new customer (journey)",
            completionProvider = JurisdictionCompletionProvider.BEAN_NAME)
    public String registerCustomer(
            @Option(longName = "resend", shortName = 'r', defaultValue = "false",
                    description = "Resend the previous submission. Replays it under the same key, "
                                  + "unless --key is given, which submits the same body under that key") boolean resend,
            @Option(longName = "key", shortName = 'k',
                    description = "Idempotency key. Random if omitted, or the previous key with --resend") String key,
            @Option(longName = "jurisdiction", shortName = 'j',
                    description = "Customer jurisdiction, e.g. SE. The form's if omitted") Jurisdiction jurisdiction) {

        if (resend && lastSubmission == null) {
            throw new IllegalArgumentException("No previous registration submission to resend");
        }
        if (resend && jurisdiction != null) {
            throw new IllegalArgumentException(
                    "--jurisdiction can't be combined with --resend, which submits the previous body");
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
                    lastSubmission.body());

            response = customerClient.submit(lastSubmission);
        } else {
            Link formLink = customerClient.root().requiredLink(CustomerLinkRelations.REGISTRATION_REL);

            // Ask for HAL-FORMS, so the form carries the templates describing how to submit it
            Representation form = customerClient.get(formLink.toUri(), HypermediaClient.HAL_FORMS_JSON);

            // The 'registration' link is the documented affordance, its template says how to use it
            Link registrationLink = form.requiredLink(CustomerLinkRelations.REGISTRATION_REL);

            Template template = form.requiredTemplateFor(registrationLink);

            JsonNode modifiedForm = form.properties(jsonNode -> {
                if (jurisdiction != null) {
                    // In the wire format (@JsonValue), not the constant name
                    ((ObjectNode) jsonNode).put("jurisdiction", jurisdiction.toJson());
                }
            });

            lastSubmission = Submission.of(
                    template,
                    Map.of(WebConstants.HEADER_IDEMPOTENCY_KEY, idempotencyKey),
                    modifiedForm);

            response = customerClient.submit(lastSubmission);
        }

        Representation registration = response.representation();

        Table table = new Table("Property", "Value");
        table.addRow("ID", registration.get("id").asString());
        table.addRow("Name", registration.get("name").asString());
        table.addRow("Email", registration.get("email").asString());
        table.addRow("Jurisdiction", registration.get("jurisdiction").asString());
        table.addRow("Status", registration.get("status").asString());
        table.addRow("Status Detail", registration.get("statusDetail").asString(""));
        table.addRow("Spending Budget", registration.get("spendingBudget").path("amount").asString("n/a"));

        publishEvent(new CustomerRegistrationEvent(registration));

        return String.join(System.lineSeparator(),
                "%s %s".formatted(response.status(), response.headers().getFirst(HttpHeaders.LOCATION)),
                "Idempotency-Key: %s (replayed: %s)"
                        .formatted(idempotencyKey,
                                response.headers().getFirst(WebConstants.HEADER_IDEMPOTENCY_REPLAYED)),
                "", table.render());
    }

    @Command(name = {"list", "registrations"},
            group = CommandGroups.CUSTOMER,
            exitStatusExceptionMapper = "commandExceptionMapper",
            alias = "lr",
            description = "List customer registrations")
    public String listCustomers(
            @Option(longName = "limit", shortName = 'l', defaultValue = "15",
                    description = "Maximum number of customers to list") int limit) {
        Representation firstPage = customerClient.follow(customerClient.root(),
                CustomerLinkRelations.CUSTOMER_COLL_REL);

        List<Representation> customers = new ArrayList<>();
        Optional<Representation> page = Optional.of(firstPage);
        while (page.isPresent() && customers.size() < limit) {
            page.get().embedded(CustomerLinkRelations.CUSTOMER_COLL_REL).stream()
                    .limit(limit - customers.size())
                    .forEach(customers::add);
            page = customerClient.followIfPresent(page.get(), CustomerLinkRelations.NEXT);
        }

        Table table = new Table("ID", "Name", "E-mail", "Jurisdiction", "Status", "Status Detail", "Spending Budget");
        customers.forEach(customer -> table.addRow(
                customer.get("id").asString(),
                customer.get("name").asString(),
                customer.get("email").asString(),
                customer.get("jurisdiction").asString(),
                customer.get("status").asString(),
                customer.get("statusDetail").asString(""),
                customer.get("spendingBudget").path("amount").asString("n/a")
        ));

        return String.join(System.lineSeparator(),
                "%n%d of %d customers".formatted(customers.size(),
                        firstPage.get("page").path("totalElements").asLong(customers.size())),
                "", table.render());
    }
}
