package se.cloudneutral.betting.wagering;

import java.util.List;

import se.cloudneutral.betting.core.test.AbstractProductionMigrationStrategyTest;
import se.cloudneutral.betting.core.test.IntegrationTest;

/**
 * The production migration strategy must migrate an empty {@code wagering_it} database
 * and pass validation on an already-migrated one.
 */
@IntegrationTest
class WageringProductionMigrationStrategyTest extends AbstractProductionMigrationStrategyTest {
    @Override
    protected List<String> expectedVersions() {
        return List.of("1", "2");
    }

    @Override
    protected int expectedChangefeeds() {
        return 3;
    }
}
