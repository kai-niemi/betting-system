package se.cloudneutral.betting.wallet;

import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Jurisdiction;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.test.AbstractWebTest;
import se.cloudneutral.betting.core.test.IntegrationTest;
import se.cloudneutral.betting.wallet.saga.RegistrationProcessor;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@IntegrationTest
class WalletWebTest extends AbstractWebTest {
    @Autowired
    private RegistrationProcessor registrationProcessor;

    @Autowired
    private DataSource dataSource;

    /**
     * Registers a customer and returns its customer account id and its operator account id.
     */
    private UUID[] accounts() {
        UUID customerId = UUID.randomUUID();
        RegistrationJourney journey = new RegistrationJourney();
        journey.setEventId(customerId);
        journey.setEntityId(customerId);
        journey.setName("web-" + customerId);
        journey.setJurisdiction(Jurisdiction.SE);
        journey.setStatus(Status.PENDING);
        registrationProcessor.createAccounts(journey);
        return new JdbcTemplate(dataSource).queryForObject(
                "SELECT id, operator_id FROM account WHERE foreign_id = ?",
                (rs, rowNum) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}, customerId);
    }

    @Test
    void indexAdvertisesAccountCollections() throws Exception {
        mvc.perform(get("/").accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$._links['wallet:customer-accounts'].href", endsWith("/api/account/customer")))
                .andExpect(jsonPath("$._links['wallet:operator-accounts'].href", endsWith("/api/account/operator")));
    }

    @Test
    void accountsAreReadOnly() throws Exception {
        // No update or delete: the accounts are written only by the saga steps
        UUID[] ids = accounts();
        String customerAccount = "/api/account/customer/" + ids[0];
        String operatorAccount = "/api/account/operator/" + ids[1];

        mvc.perform(get(customerAccount).accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$._templates").doesNotExist());
        mvc.perform(get(operatorAccount).accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$._templates").doesNotExist());

        mvc.perform(patch(customerAccount).contentType(MediaType.APPLICATION_JSON).content("{\"closed\":true}"))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(patch(operatorAccount).contentType(MediaType.APPLICATION_JSON).content("{\"closed\":true}"))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(delete(operatorAccount))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(delete(customerAccount))
                .andExpect(status().isMethodNotAllowed());
    }
}
