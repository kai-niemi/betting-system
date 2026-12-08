package se.cloudneutral.betting.wagering.web;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.hateoas.EntityModel;
import org.springframework.hateoas.Link;
import org.springframework.hateoas.mediatype.Affordances;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;

import se.cloudneutral.betting.api.http.WritablePayloadMetadata;
import se.cloudneutral.betting.api.model.Outcome;
import se.cloudneutral.betting.wagering.domain.Race;
import se.cloudneutral.betting.wagering.service.BetSettlementService;
import se.cloudneutral.betting.wagering.service.PlacementsInFlightException;
import se.cloudneutral.betting.wagering.service.RaceClosedException;
import se.cloudneutral.betting.wagering.service.RaceService;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@RestController
@RequestMapping(path = "/api/settlement")
public class SettlementController {
    private final Logger logger = LoggerFactory.getLogger(getClass());

    @Autowired
    private RaceService raceService;

    @Autowired
    private BetSettlementService betSettlementService;

    @GetMapping
    public EntityModel<SettlementRequest> getSettlementForm() {
        SettlementRequest settlementRequest = new SettlementRequest(
                ThreadLocalRandom.current().nextBoolean() ? Outcome.WIN : Outcome.LOSE
        );

        Link self = linkTo(methodOn(getClass())
                .getSettlementForm())
                .withSelfRel();

        // Built rather than derived with afford(..), which would advertise every component of the
        // request record as read-only, see WritablePayloadMetadata
        Link create = Affordances.of(linkTo(methodOn(getClass())
                        .settleBets(null))
                        .withRel(LinkRelations.BET_SETTLEMENT)
                        .withTitle("Submit this form to settle bets"))
                .afford(HttpMethod.POST)
                .withName("settleBets")
                .withInput(WritablePayloadMetadata.of(SettlementRequest.class))
                .withInputMediaType(MediaType.APPLICATION_JSON)
                .toLink();

        // The state of the form is the request to submit, so it is described by the request schema
        return EntityModel.of(settlementRequest, self, create,
                ProfileController.describedBy(ProfileController.SETTLEMENT_REQUEST));
    }

    @PostMapping(path = "/{raceId}")
    public HttpEntity<Void> settleBets(@PathVariable(value = "raceId") UUID raceId,
                                       @Valid @RequestBody SettlementRequest request) {
        betSettlementService.settleBets(raceId, request.outcome());
        return ResponseEntity.ok().build();
    }

    @PostMapping
    public HttpEntity<Void> settleBets(@Valid @RequestBody SettlementRequest request) {
        Page<Race> page = raceService.findRacesWithUnsettledBets(PageRequest.ofSize(32));
        for (; ; ) {
            page.forEach(x -> {
                try {
                    betSettlementService.settleBets(x.getId(), request.outcome());
                } catch (PlacementsInFlightException e) {
                    // Settled by a later run, once its placements are decided
                    logger.warn("Skipping race: {}", e.getMessage());
                } catch (RaceClosedException e) {
                    // Settled concurrently since this page was read
                    logger.warn("Skipping race: {}", e.getMessage());
                }
            });
            if (page.hasNext()) {
                page = raceService.findRacesWithUnsettledBets(page.nextPageable());
            } else {
                break;
            }
        }
        return ResponseEntity.ok().build();
    }
}
