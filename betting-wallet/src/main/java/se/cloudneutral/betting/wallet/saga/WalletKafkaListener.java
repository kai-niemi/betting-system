package se.cloudneutral.betting.wallet.saga;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.api.event.BetPlacementEvent;
import se.cloudneutral.betting.api.event.BetSettlementEvent;
import se.cloudneutral.betting.api.event.RegistrationEvent;
import se.cloudneutral.betting.api.event.TopicNames;
import se.cloudneutral.betting.api.http.BetPlacementJourney;
import se.cloudneutral.betting.api.http.BetSettlementJourney;
import se.cloudneutral.betting.api.http.RegistrationJourney;
import se.cloudneutral.betting.api.model.Status;
import se.cloudneutral.betting.core.annotation.SagaStepAction;

/**
 * Event listener for the bet placement journey (Saga).
 * <p>
 * The process steps for wallet is to transfer the bet wager
 * amount from the customers account to the operators account.
 * <p>
 * In the event of a Saga rollback, the transfer is reversed.
 */
@Component
@SagaStepAction(description = "Receives registration, bet placement and bet settlement events")
public class WalletKafkaListener {
    private final Logger logger = LoggerFactory.getLogger(getClass());

    @Autowired
    private BettingProcessor bettingFacade;

    @Autowired
    private RegistrationProcessor registrationFacade;

    @KafkaListener(id = "registration", topics = "${app.kafka.topic-prefix:}"
                                                 + TopicNames.REGISTRATION, groupId = "${app.kafka.topic-prefix:}wallet",
            properties = {"spring.json.value.default.type=se.cloudneutral.betting.api.event.RegistrationEvent"})
    public void onRegistrationEvent(RegistrationEvent event) {
        RegistrationJourney registrationJourney = event.getPayload();

        if (registrationJourney.getStatus().equals(Status.PENDING)) {
            registrationFacade.createAccounts(registrationJourney);
        } else if (registrationJourney.getStatus().equals(Status.ROLLBACK)) {
            registrationFacade.reverseAccounts(registrationJourney);
        } else {
            logger.debug("RegistrationEvent received with status: %s".formatted(registrationJourney.getStatus()));
        }
    }

    @KafkaListener(id = "placement", topics = "${app.kafka.topic-prefix:}"
                                              + TopicNames.PLACEMENT, groupId = "${app.kafka.topic-prefix:}wallet",
            properties = {"spring.json.value.default.type=se.cloudneutral.betting.api.event.BetPlacementEvent"})
    public void onBetPlacementEvent(BetPlacementEvent event) {
        BetPlacementJourney placement = event.getPayload();

        if (placement.getStatus().equals(Status.PENDING)) {
            bettingFacade.placeWager(placement);
        } else if (placement.getStatus().equals(Status.ROLLBACK)) {
            bettingFacade.cancelWager(placement);
        } else {
            logger.debug("BetPlacementEvent received with status: %s".formatted(placement.getStatus()));
        }
    }

    @KafkaListener(id = "settlement", topics = "${app.kafka.topic-prefix:}"
                                               + TopicNames.SETTLEMENT, groupId = "${app.kafka.topic-prefix:}wallet",
            properties = {"spring.json.value.default.type=se.cloudneutral.betting.api.event.BetSettlementEvent"})
    public void onBetSettlementEvent(BetSettlementEvent event) {
        BetSettlementJourney settlement = event.getPayload();

        if (settlement.getStatus().equals(Status.PENDING)) {
            bettingFacade.transferPayout(settlement);
        } else {
            logger.debug("BetSettlementEvent received with status: %s".formatted(settlement.getStatus()));
        }
    }
}
