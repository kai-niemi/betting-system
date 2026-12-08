package se.cloudneutral.betting.client.command;

import java.net.URI;
import java.util.Optional;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

import tools.jackson.databind.JsonNode;

import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.client.hypermedia.CustomerClient;
import se.cloudneutral.betting.client.hypermedia.HypermediaClient;
import se.cloudneutral.betting.client.hypermedia.Representation;
import se.cloudneutral.betting.client.hypermedia.Response;
import se.cloudneutral.betting.client.hypermedia.Submission;
import se.cloudneutral.betting.client.hypermedia.TestRepresentations;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Tag("unit")
class CustomerCommandsTest {
    @Test
    void customerWithoutSpendingBudgetIsListedAsNotApplicable() {
        // Every customer has a budget, but a null one must not break the listing
        Representation customers = TestRepresentations.of("""
                {"_embedded": {"%s": [{
                    "id": "c1", "name": "Ada", "email": "ada@betting.com", "jurisdiction": "SE",
                    "status": "approved", "spendingBudget": null
                }]}, "page": {"totalElements": 1}}
                """.formatted(CustomerLinkRelations.CUSTOMER_COLL_REL));
        CustomerClient client = mock(CustomerClient.class);
        when(client.follow(any(), eq(CustomerLinkRelations.CUSTOMER_COLL_REL))).thenReturn(customers);
        when(client.followIfPresent(any(), anyString())).thenReturn(Optional.empty());

        String listing = new CustomerCommands(client).listCustomers(15);

        assertThat(listing).contains("1 of 1 customers").contains("Ada").contains("n/a");
    }

    @Test
    void statusDetailIsListedAndANullOneIsLeftBlank() {
        Representation customers = TestRepresentations.of("""
                {"_embedded": {"%s": [
                    {"id": "c1", "name": "Ada", "email": "ada@betting.com", "jurisdiction": "SE",
                     "status": "rollback", "statusDetail": "Jurisdiction not licensed: SE", "spendingBudget": null},
                    {"id": "c2", "name": "Bo", "email": "bo@betting.com", "jurisdiction": "SE",
                     "status": "pending", "statusDetail": null, "spendingBudget": null}
                ]}, "page": {"totalElements": 2}}
                """.formatted(CustomerLinkRelations.CUSTOMER_COLL_REL));
        CustomerClient client = mock(CustomerClient.class);
        when(client.follow(any(), eq(CustomerLinkRelations.CUSTOMER_COLL_REL))).thenReturn(customers);
        when(client.followIfPresent(any(), anyString())).thenReturn(Optional.empty());

        String listing = new CustomerCommands(client).listCustomers(15);

        assertThat(listing).contains("Status Detail").contains("Jurisdiction not licensed: SE")
                .doesNotContain("null");
    }

    @Test
    void givenJurisdictionIsSubmittedInTheWireFormat() {
        CustomerClient client = registrationClient();

        commands(client).registerCustomer(false, null, Jurisdiction.FI);

        assertThat(submittedBody(client).path("jurisdiction").asString()).isEqualTo("fi");
    }

    @Test
    void withoutJurisdictionTheFormsOneIsSubmitted() {
        CustomerClient client = registrationClient();

        commands(client).registerCustomer(false, null, null);

        assertThat(submittedBody(client).path("jurisdiction").asString()).isEqualTo("se");
    }

    @Test
    void jurisdictionWithResendIsRefused() {
        CustomerClient client = registrationClient();
        CustomerCommands commands = commands(client);
        commands.registerCustomer(false, null, null);

        assertThatThrownBy(() -> commands.registerCustomer(true, null, Jurisdiction.FI))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("--jurisdiction");
        verify(client, times(1)).submit(any());
    }

    private static CustomerCommands commands(CustomerClient client) {
        CustomerCommands commands = new CustomerCommands(client);
        ReflectionTestUtils.setField(commands, "applicationEventPublisher", mock(ApplicationEventPublisher.class));
        return commands;
    }

    /**
     * A client serving a registration form (jurisdiction "se", as the service's) and answering any submission
     * with a pending customer.
     */
    private static CustomerClient registrationClient() {
        Representation root = TestRepresentations.of("""
                {"_links": {"%s": {"href": "http://localhost:8090/api/registration"}}}
                """.formatted(CustomerLinkRelations.REGISTRATION_REL));
        Representation form = TestRepresentations.of("""
                {"_links": {"self": {"href": "http://localhost:8090/api/registration"},
                            "%s": {"href": "http://localhost:8090/api/registration"}},
                 "operatorId": "o1", "email": "ada@betting.com", "name": "Ada", "jurisdiction": "se",
                 "_templates": {"default": {"method": "POST", "contentType": "application/json"}}}
                """.formatted(CustomerLinkRelations.REGISTRATION_REL));
        Representation customer = TestRepresentations.of("""
                {"id": "c1", "name": "Ada", "email": "ada@betting.com", "jurisdiction": "se", "status": "pending"}
                """);
        CustomerClient client = mock(CustomerClient.class);
        when(client.root()).thenReturn(root);
        when(client.get(any(URI.class), eq(HypermediaClient.HAL_FORMS_JSON))).thenReturn(form);
        when(client.submit(any())).thenReturn(new Response(HttpStatus.CREATED, new HttpHeaders(), customer));
        return client;
    }

    private static JsonNode submittedBody(CustomerClient client) {
        ArgumentCaptor<Submission> submission = ArgumentCaptor.forClass(Submission.class);
        verify(client).submit(submission.capture());
        return submission.getValue().body();
    }
}
