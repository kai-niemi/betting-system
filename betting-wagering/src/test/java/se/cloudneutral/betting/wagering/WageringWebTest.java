package se.cloudneutral.betting.wagering;

import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import se.cloudneutral.betting.api.http.WebConstants;
import se.cloudneutral.betting.core.test.AbstractWebTest;
import se.cloudneutral.betting.core.test.IntegrationTest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.hasItems;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@IntegrationTest
class WageringWebTest extends AbstractWebTest {
    private static final String RELS = "https://betting-system.cloudneutral.se/rels/";

    @Autowired
    private DataSource dataSource;

    private UUID openRace() {
        return new JdbcTemplate(dataSource).queryForObject(
                "SELECT id FROM race WHERE outcome = 'PENDING' LIMIT 1", UUID.class);
    }

    private ResultActions placeBet(String body) throws Exception {
        return mvc.perform(post("/api/placement")
                .header(WebConstants.HEADER_IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static String placement(UUID raceId, String amount) {
        return """
                {"customerId":"%s","raceId":"%s","stake":{"amount":%s,"currency":"USD"},"betType":"win"}
                """.formatted(UUID.randomUUID(), raceId, amount);
    }

    @Test
    void indexAdvertisesLinksAndTheSettlementTemplate() throws Exception {
        mvc.perform(get("/").accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$._links.self.href").exists())
                .andExpect(jsonPath("$._links['wagering:races'].href", endsWith("/api/race")))
                .andExpect(jsonPath("$._links['wagering:bet-placement'].href", endsWith("/api/placement")))
                .andExpect(jsonPath("$._links.curies[0].href").value(RELS + "{rel}"))
                .andExpect(jsonPath("$._templates.settleBets.method").value("POST"))
                .andExpect(jsonPath("$._templates.settleBets.target", endsWith("/api/settlement")));
    }

    @Test
    void indexAdvertisesARaceByIdLink() throws Exception {
        mvc.perform(get("/").accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$._links['wagering:race'].href", endsWith("/api/race/{id}")))
                .andExpect(jsonPath("$._links['wagering:race'].templated").value(true));
    }

    @Test
    void openRaceAdvertisesItsSettlementTemplate() throws Exception {
        UUID id = openRace();
        mvc.perform(get("/api/race/{id}", id).accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()))
                .andExpect(jsonPath("$._links['wagering:bet-settlement'].href",
                        endsWith("/api/settlement/" + id)))
                .andExpect(jsonPath("$._templates.settleRace.method").value("POST"))
                .andExpect(jsonPath("$._templates.settleRace.target", endsWith("/api/settlement/" + id)))
                .andExpect(jsonPath("$._templates.settleRace.properties[*].name", hasItems("outcome")));
    }

    @Test
    void settledRaceAdvertisesNoSettlement() throws Exception {
        UUID id = UUID.randomUUID();
        new JdbcTemplate(dataSource).update(
                "INSERT INTO race (id, track, horse, odds, outcome) VALUES (?, 'it-track', 'it-horse', 2.0, 'WIN')",
                id);
        mvc.perform(get("/api/race/{id}", id).accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("win"))
                .andExpect(jsonPath("$._links['wagering:bet-settlement']").doesNotExist())
                .andExpect(jsonPath("$._templates").doesNotExist());
    }

    @Test
    void racesAreEmbeddedAsRacesWithTheirIds() throws Exception {
        mvc.perform(get("/api/race").accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$._embedded['wagering:races'][0].id").exists());
    }

    @Test
    void placementFormAdvertisesThePlaceBetTemplate() throws Exception {
        mvc.perform(get("/api/placement").accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$._templates.placeBet.method").value("POST"))
                .andExpect(jsonPath("$._templates.placeBet.properties[*].name",
                        hasItems("betType", "customerId", "raceId", "stake")))
                .andExpect(jsonPath("$._links.describedby.href", endsWith("/profiles/placement")));
    }

    @Test
    void placementProfileIsAJsonSchema() throws Exception {
        mvc.perform(get("/profiles/placement").accept(MediaType.parseMediaType("application/schema+json")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.properties.stake").exists())
                .andExpect(jsonPath("$.properties.raceId").exists());
    }

    @Test
    void missingRaceAndBetAreNotFoundWithProblemDetail() throws Exception {
        mvc.perform(get("/api/race/{id}", UUID.randomUUID()).accept(HAL_FORMS))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Race Not Found"));
        mvc.perform(get("/api/bet/{id}", UUID.randomUUID()).accept(HAL_FORMS))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Bet Not Found"));
    }

    @Test
    void validPlacementIsCreated() throws Exception {
        placeBet(placement(openRace(), "5.00"))
                .andExpect(status().isCreated());
    }

    @Test
    void placementWithMissingFieldsIsBadRequest() throws Exception {
        // MethodArgumentNotValidException must be a 400
        placeBet("{}")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void placementWithMalformedAmountIsBadRequest() throws Exception {
        // 5.0 has the wrong scale for USD; Money's constructor rejects it during deserialization
        placeBet(placement(openRace(), "5.0"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void placementWithNonPositiveStakeIsBadRequest() throws Exception {
        placeBet(placement(openRace(), "0.00"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void placementWithoutIdempotencyKeyIsBadRequest() throws Exception {
        mvc.perform(
                        post("/api/placement").contentType(MediaType.APPLICATION_JSON).content(placement(openRace(), "5.00")))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void placementOnUnknownRaceIsNotFoundAndOnSettledRaceIsConflict() throws Exception {
        placeBet(placement(UUID.randomUUID(), "5.00"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        UUID settled = openRace();
        new JdbcTemplate(dataSource).update("UPDATE race SET outcome = 'WIN' WHERE id = ?", settled);
        placeBet(placement(settled, "5.00"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void settlementWithAPlacementInFlightIsAConflict() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        UUID raceId = UUID.randomUUID();
        UUID betId = UUID.randomUUID();
        jdbc.update("INSERT INTO race (id, track, horse, odds) VALUES (?, 'it-track', 'it-horse', 2.0)", raceId);
        jdbc.update("INSERT INTO bet (id, race_id, customer_id, stake, stake_currency, bet_type, placement_status) "
                    + "VALUES (?, ?, ?, 5.00, 'USD', 'WIN', 'PENDING')", betId, raceId, UUID.randomUUID());
        jdbc.update("INSERT INTO saga (id, type, state, deadline, created_at, updated_at) "
                    + "VALUES (?, 'placement', 'AWAITING_REPLIES', now() + INTERVAL '7 minutes', now(), now())", betId);

        mvc.perform(post("/api/settlement/{raceId}", raceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\": \"win\"}"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail", containsString("placements in flight")));
    }

    @Test
    void raceEndpointsAreCurrentReads() throws Exception {
        // Current reads: a new race, and a change to it, are visible at once, in both endpoints
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        long before = totalRaces();
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO race (id, track, horse, odds) VALUES (?, 'it-track', 'it-horse', 2.0)", id);
        jdbc.update("UPDATE race SET odds = 3.5 WHERE id = ?", id);

        mvc.perform(get("/api/race/{id}", id).accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.odds").value(3.5));
        // The listing is paged (the seeded races fill many pages), so its count shows the new race
        assertThat(totalRaces()).isGreaterThan(before);
    }

    private long totalRaces() throws Exception {
        String body = mvc.perform(get("/api/race").accept(HAL_FORMS))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.page.totalElements")).longValue();
    }
}
