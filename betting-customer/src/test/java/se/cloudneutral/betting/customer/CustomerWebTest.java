package se.cloudneutral.betting.customer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import se.cloudneutral.betting.api.http.WebConstants;
import se.cloudneutral.betting.core.test.AbstractWebTest;
import se.cloudneutral.betting.core.test.IntegrationTest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@IntegrationTest
class CustomerWebTest extends AbstractWebTest {
    private ResultActions register(String email, String name, String jurisdiction) throws Exception {
        return mvc.perform(post("/api/customer/registration")
                .header(WebConstants.HEADER_IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"operatorId":"%s","email":"%s","name":"%s","jurisdiction":"%s"}
                        """.formatted(UUID.randomUUID(), email, name, jurisdiction)));
    }

    // email is unique in the customer table
    private static String uniqueEmail() {
        return "ada." + UUID.randomUUID().toString().substring(0, 8) + "@betting.com";
    }

    @Test
    void indexAdvertisesTheRegistrationForm() throws Exception {
        mvc.perform(get("/").accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$._links['customer:registration'].href", endsWith("/api/customer/registration")))
                .andExpect(jsonPath("$._links['customer:customers'].href", endsWith("/api/customer")));
    }

    @Test
    void registrationFormAdvertisesTheRegisterTemplate() throws Exception {
        mvc.perform(get("/api/customer/registration").accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$._templates.registerCustomer.method").value("POST"))
                .andExpect(jsonPath("$._templates.registerCustomer.properties[*].name",
                        hasItems("email", "jurisdiction", "name", "operatorId")))
                .andExpect(jsonPath("$.email", endsWith("@betting.com")));
    }

    @Test
    void validRegistrationIsCreated() throws Exception {
        register(uniqueEmail(), "Ada Lovelace", "se")
                .andExpect(status().isCreated());
    }

    @Test
    void customersAreReadOnly() throws Exception {
        // No update or delete: a customer is written only by registration and its saga
        String location = register(uniqueEmail(), "Ada Lovelace", "se")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getHeader("Location");

        mvc.perform(get(location).accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$._templates").doesNotExist());
        mvc.perform(patch(location).contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Ada\"}"))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(delete(location))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    void invalidEmailIsBadRequest() throws Exception {
        register("Juana Farley", "Juana Farley", "se")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void blankNameIsBadRequest() throws Exception {
        register(uniqueEmail(), "  ", "se")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void unknownJurisdictionIsBadRequest() throws Exception {
        register(uniqueEmail(), "Ada Lovelace", "xx")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void duplicateEmailIsConflictWithGenericDetail() throws Exception {
        String email = uniqueEmail();
        register(email, "Ada Lovelace", "se")
                .andExpect(status().isCreated());

        register(email, "Ada Byron", "se")
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(409))
                // no constraint names, SQL or values in the response
                .andExpect(jsonPath("$.detail", not(containsString("customer_email_key"))))
                .andExpect(jsonPath("$.detail", not(containsString(email))))
                .andExpect(jsonPath("$.detail", not(containsString("SQL"))));
    }

    @Test
    void concurrentRegistrationsWithTheSameEmailCreateOne() throws Exception {
        String email = uniqueEmail();
        int n = 4;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < n; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    return register(email, "Ada Lovelace", "se").andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
        }
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> f : results) {
            statuses.add(f.get());
        }
        assertThat(statuses).containsOnly(201, 409);
        assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
    }
}
