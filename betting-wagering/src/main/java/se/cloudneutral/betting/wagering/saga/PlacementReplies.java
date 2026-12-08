package se.cloudneutral.betting.wagering.saga;

import se.cloudneutral.betting.api.event.BetPlacementEvent;

/**
 * Both participants' replies to one placement, as paired by the stream join. The join only
 * correlates; the decision is taken by {@link CoordinatorKafkaListener} in one transaction.
 */
public record PlacementReplies(BetPlacementEvent wallet, BetPlacementEvent customer) {
}
