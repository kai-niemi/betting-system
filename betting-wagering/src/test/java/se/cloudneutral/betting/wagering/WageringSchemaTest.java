package se.cloudneutral.betting.wagering;

import java.util.Map;

import se.cloudneutral.betting.core.test.AbstractSchemaTest;
import se.cloudneutral.betting.core.test.IntegrationTest;

@IntegrationTest
class WageringSchemaTest extends AbstractSchemaTest {
    @Override
    protected Map<String, String> expectedTtls() {
        return Map.of("outbox", "01:00:00");
    }
}
