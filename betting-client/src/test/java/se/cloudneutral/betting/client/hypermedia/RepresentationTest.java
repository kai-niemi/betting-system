package se.cloudneutral.betting.client.hypermedia;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Parsing of recorded HAL-FORMS responses (src/test/resources/hal, see README there).
 */
@Tag("unit")
class RepresentationTest {
    private static final String RELS = "https://betting-system.cloudneutral.se/rels/";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static Representation fixture(String name) {
        try (InputStream in = RepresentationTest.class.getResourceAsStream("/hal/" + name)) {
            return new Representation(MAPPER.readTree(in));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Representation json(String json) {
        return new Representation(MAPPER.readTree(json));
    }

    // --- links

    @Test
    void curiedRelationsAreMatchedOnTheirExpandedUri() {
        Representation index = fixture("wagering-index.json");

        Link races = index.requiredLink(RELS + "races");

        assertThat(races.href()).isEqualTo("http://localhost:8092/api/race");
        assertThat(races.title()).isEqualTo("Collection of races");
        assertThat(races.templated()).isFalse();
        assertThat(races.toUri()).isEqualTo(URI.create("http://localhost:8092/api/race"));
    }

    @Test
    void curiePrefixIsNotPartOfTheContract() {
        // The client must not depend on the prefix the server chooses
        assertThat(fixture("wagering-index.json").link("wagering:races")).isEmpty();

        Representation renamed = json("""
                {"_links":{"x:races":{"href":"http://h/api/race"},
                  "curies":[{"href":"https://betting-system.cloudneutral.se/rels/{rel}","name":"x","templated":true}]}}
                """);
        assertThat(renamed.requiredLink(RELS + "races").href()).isEqualTo("http://h/api/race");
    }

    @Test
    void registeredRelationsAreMatchedAsIs() {
        assertThat(fixture("wagering-index.json").requiredLink("self").href()).isEqualTo("http://localhost:8092/");
    }

    @Test
    void missingRelationIsEmptyOrFails() {
        Representation walletIndex = fixture("wallet-index.json");

        // The recorded wallet index has no self link (the customer and wagering indexes do)
        assertThat(walletIndex.link("self")).isEmpty();
        assertThatThrownBy(() -> walletIndex.requiredLink(RELS + "nope"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("has no '" + RELS + "nope' link");
        assertThat(walletIndex.requiredLink(RELS + "customer-accounts").href())
                .isEqualTo("http://localhost:8091/api/account/customer");
    }

    @Test
    void linkArrayUsesTheFirstEntry() {
        Representation representation = json("""
                {"_links":{"item":[{"href":"http://h/1"},{"href":"http://h/2"}]}}
                """);
        assertThat(representation.requiredLink("item").href()).isEqualTo("http://h/1");
    }

    @Test
    void templatedLinksMustBeExpanded() {
        Link link = json("""
                {"_links":{"search":{"href":"http://h/api/bet{?page,size}","templated":true}}}
                """).requiredLink("search");

        assertThatThrownBy(link::toUri).isInstanceOf(IllegalStateException.class).hasMessageContaining("templated");
        assertThat(link.expand(Map.of("page", 2))).isEqualTo(URI.create("http://h/api/bet?page=2"));
        assertThat(link.expand(Map.of())).isEqualTo(URI.create("http://h/api/bet"));
    }

    // --- embedded

    @Test
    void embeddedResourcesAreFoundByExpandedRelAndInheritCuries() {
        Representation collection = fixture("customer-collection.json");

        List<Representation> customers = collection.embedded(RELS + "customers");

        assertThat(customers).hasSize(1);
        Representation customer = customers.get(0);
        assertThat(customer.get("status").asString()).isEqualTo("approved");
        assertThat(customer.get("spendingBudget").path("currency").asString()).isEqualTo("USD");
        assertThat(customer.requiredLink("self").href()).startsWith("http://localhost:8090/api/customer/");
        assertThat(collection.get("page").path("totalElements").asInt()).isEqualTo(1);
        assertThat(collection.embedded(RELS + "nope")).isEmpty();
    }

    // --- templates

    @Test
    void templateWithoutTargetTargetsTheResourceItself() {
        Representation form = fixture("placement-form.json");

        List<Template> templates = form.templates();

        assertThat(templates).containsExactly(
                new Template("placeBet", "POST", "application/json", "http://localhost:8092/api/placement"));
        Link submit = form.requiredLink(RELS + "bet-placement");
        assertThat(form.requiredTemplateFor(submit).name()).isEqualTo("placeBet");
    }

    @Test
    void templateWithTargetAndDefaultContentType() {
        Representation index = fixture("wagering-index.json");

        assertThat(index.templates()).containsExactly(
                new Template("settleBets", "POST", "application/json", "http://localhost:8092/api/settlement"));
        Link settlement = index.requiredLink(RELS + "bet-settlement");
        assertThat(index.templateFor(settlement)).map(Template::name).contains("settleBets");
        assertThat(index.templateFor(index.requiredLink(RELS + "races"))).isEmpty();
        assertThatThrownBy(() -> index.requiredTemplateFor(index.requiredLink(RELS + "races")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void plainHalHasNoTemplates() {
        assertThat(fixture("customer-collection.json").templates()).isEmpty();
    }

    // --- state

    @Test
    void propertiesExcludeHypermediaControls() {
        Representation form = fixture("placement-form.json");

        JsonNode state = form.properties();

        assertThat(state.has("_links")).isFalse();
        assertThat(state.has("_templates")).isFalse();
        assertThat(state.path("betType").asString()).isEqualTo("win");
        assertThat(state.path("stake").path("amount").decimalValue()).isEqualByComparingTo("5.00");
    }

    @Test
    void propertiesWithConsumerWorkOnACopy() {
        Representation form = fixture("placement-form.json");

        JsonNode edited = form.properties(body -> ((ObjectNode) body).put("betType", "each_way"));

        assertThat(edited.path("betType").asString()).isEqualTo("each_way");
        assertThat(form.get("betType").asString()).isEqualTo("win");
    }

    @Test
    void emptyBodyHasNoLinksOrState() {
        Representation empty = new Representation(null);

        assertThat(empty.link("self")).isEmpty();
        assertThat(empty.embedded("anything")).isEmpty();
        assertThat(empty.templates()).isEmpty();
        assertThat(empty.properties().isNull()).isTrue();
    }
}
