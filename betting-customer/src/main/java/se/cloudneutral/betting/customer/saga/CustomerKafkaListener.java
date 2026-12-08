package se.cloudneutral.betting.customer.saga;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.api.event.BetPlacementEvent;
import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.annotation.SagaStepAction;
import se.cloudneutral.betting.customer.service.SpendingBudgetService;

/**
 * Event listener for the bet placement journey (Saga).
 * <p>
 * The process steps for customer is to debit the spending budget
 * for the bet wager amount. This step is approved only
 * if the spending limit is not exceeded.
 * <p>
 * In the event of a Saga rollback, the spending limit is restored
 * to the previous state.
 */
@Component
@SagaStepAction(description = "Receives bet placement events")
public class CustomerKafkaListener {
    private final Logger logger = LoggerFactory.getLogger(getClass());

    @Autowired
    private SpendingBudgetService spendingBudgetService;


    @KafkaListener(id = "placement", topics = "${app.kafka.topic-prefix:}"
                                              + TopicNames.PLACEMENT, groupId = "${app.kafka.topic-prefix:}customer",
            properties = {"spring.json.value.default.type=se.cloudneutral.betting.api.event.BetPlacementEvent"})
    public void onBetPlacementEvent(BetPlacementEvent event) {
        BetPlacementJourney placement = event.getPayload();

        if (placement.getStatus().equals(Status.PENDING)) {
            spendingBudgetService.acquireSpendingCredits(placement);
        } else if (placement.getStatus().equals(Status.ROLLBACK)) {
            spendingBudgetService.releaseSpendingCredits(placement);
        } else {
            logger.debug("BetPlacement event received with status: %s".formatted(placement.getStatus()));
        }
    }
}
