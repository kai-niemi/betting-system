package se.cloudneutral.betting.wagering.saga;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.api.event.BetSettlementEvent;
import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.core.annotation.SagaStepAction;
import se.cloudneutral.betting.wagering.service.BetPlacementService;
import se.cloudneutral.betting.wagering.service.BetSettlementService;

/**
 * The coordinator's inputs: the joined placement replies and the wallet's payout replies. Each is handled in one transaction that updates the saga, the bet and, for placement, writes
 * the decision to the outbox. Redeliveries are harmless: saga state changes are compare-and-set.
 */
@Component
@SagaStepAction(description = "Decides placements and confirms settlement payouts")
public class CoordinatorKafkaListener {
    private final BetPlacementService betPlacementService;

    private final BetSettlementService betSettlementService;

    public CoordinatorKafkaListener(BetPlacementService betPlacementService,
                                    BetSettlementService betSettlementService) {
        this.betPlacementService = betPlacementService;
        this.betSettlementService = betSettlementService;
    }

    @KafkaListener(id = "placement-decision",
            topics = "${app.kafka.topic-prefix:}" + TopicNames.PLACEMENT_REPLIES,
            groupId = "${app.kafka.topic-prefix:}betting-decision",
            properties = {
                    "spring.json.value.default.type=se.cloudneutral.betting.wagering.saga.PlacementReplies",
                    "spring.json.use.type.headers=false"})
    public void onPlacementReplies(PlacementReplies replies) {
        betPlacementService.confirmPlacement(replies.wallet(), replies.customer());
    }

    @KafkaListener(id = "settlement-payout",
            topics = "${app.kafka.topic-prefix:}" + TopicNames.WALLET_SETTLEMENT,
            groupId = "${app.kafka.topic-prefix:}betting-decision",
            properties = {"spring.json.value.default.type=se.cloudneutral.betting.api.event.BetSettlementEvent"})
    public void onPayoutReply(BetSettlementEvent event) {
        betSettlementService.confirmPayout(event.getPayload());
    }
}
