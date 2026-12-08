package se.cloudneutral.betting.customer;

import java.util.List;

import se.cloudneutral.betting.core.test.AbstractProductionMigrationStrategyTest;
import se.cloudneutral.betting.core.test.IntegrationTest;

/**
 * The production migration strategy must migrate an empty {@code customer_it} database
 * and pass validation on an already-migrated one.
 */
@IntegrationTest
class CustomerProductionMigrationStrategyTest extends AbstractProductionMigrationStrategyTest {
    @Override
    protected List<String> expectedVersions() {
        return List.of("1");
    }

    @Override
    protected int expectedChangefeeds() {
        return 2;
    }
}
