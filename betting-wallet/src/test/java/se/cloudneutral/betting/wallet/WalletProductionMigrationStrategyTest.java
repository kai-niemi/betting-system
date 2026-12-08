package se.cloudneutral.betting.wallet;

import java.util.List;

import se.cloudneutral.betting.core.test.AbstractProductionMigrationStrategyTest;
import se.cloudneutral.betting.core.test.IntegrationTest;

/**
 * The production migration strategy must migrate an empty {@code wallet_it} database
 * and pass validation on an already-migrated one.
 */
@IntegrationTest
class WalletProductionMigrationStrategyTest extends AbstractProductionMigrationStrategyTest {
    @Override
    protected List<String> expectedVersions() {
        return List.of("1");
    }

    @Override
    protected int expectedChangefeeds() {
        return 3;
    }
}
