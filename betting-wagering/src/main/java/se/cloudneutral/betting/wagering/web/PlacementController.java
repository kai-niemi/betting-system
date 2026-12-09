package se.cloudneutral.betting.wagering.web;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.hateoas.EntityModel;
import org.springframework.hateoas.IanaLinkRelations;
import org.springframework.hateoas.Link;
import org.springframework.hateoas.mediatype.Affordances;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import se.cloudneutral.betting.api.http.WebConstants;
import se.cloudneutral.betting.api.http.WritablePayloadMetadata;
import se.cloudneutral.betting.api.model.BetType;
import se.cloudneutral.betting.api.model.Money;
import se.cloudneutral.betting.core.idempotency.IdempotencyRequest;
import se.cloudneutral.betting.core.idempotency.IdempotencyResult;
import se.cloudneutral.betting.core.idempotency.IdempotencyService;
import se.cloudneutral.betting.wagering.domain.Bet;
import se.cloudneutral.betting.wagering.service.BetPlacementService;
import se.cloudneutral.betting.wagering.service.BetService;
import se.cloudneutral.betting.wagering.service.RaceService;
import se.cloudneutral.betting.wagering.web.assembler.BetModelAssembler;
import se.cloudneutral.betting.wagering.web.model.BetModel;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@RestController
@RequestMapping(path = "/api/placement")
public class PlacementController {
    @Autowired
    private RaceService raceService;

    @Autowired
    private BetPlacementService betPlacementService;

    @Autowired
    private BetService betService;

    @Autowired
    private BetModelAssembler betModelAssembler;

    @Autowired
    private IdempotencyService idempotencyService;

    @Autowired
    private HttpServletRequest httpRequest;

    @GetMapping
    public EntityModel<PlacementRequest> getPlacementForm() {
        PlacementRequest placementRequest = new PlacementRequest(
                UUID.randomUUID(),
                raceService.getRandomRace().getId(),
                Money.of("5.00", Money.USD),
                ThreadLocalRandom.current().nextBoolean() ? BetType.WIN : BetType.EACH_WAY
        );

        Link self = linkTo(methodOn(getClass())
                .getPlacementForm())
                .withSelfRel();

        // Built rather than derived with afford(..), which would advertise every component of the
        // request record as read-only, see WritablePayloadMetadata
        Link create = Affordances.of(linkTo(methodOn(getClass())
                        .placeBet(null, null))
                        .withRel(LinkRelations.BET_PLACEMENT)
                        .withTitle("Submit this form to place bet"))
                .afford(HttpMethod.POST)
                .withName("placeBet")
                .withInput(WritablePayloadMetadata.of(PlacementRequest.class))
                .withInputMediaType(MediaType.APPLICATION_JSON)
                .toLink();

        // The state of the form is the request to submit, so it is described by the request schema
        return EntityModel.of(placementRequest, self, create,
                ProfileController.describedBy(ProfileController.PLACEMENT_REQUEST));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public HttpEntity<BetModel> placeBet(
            @RequestHeader(WebConstants.HEADER_IDEMPOTENCY_KEY) String key,
            @Valid @RequestBody PlacementRequest placementRequest) {
        // Keys are scoped to the authenticated principal so that clients choosing the same key
        // never collide. Method and path are part of the request fingerprint.

        String scope = httpRequest.getUserPrincipal() != null
                ? httpRequest.getUserPrincipal().getName()
                : WebConstants.ANONYMOUS_SCOPE;

        IdempotencyResult<BetModel> result = idempotencyService.executeTransactionally(
                new IdempotencyRequest(scope, key, httpRequest.getMethod(),
                        httpRequest.getRequestURI(), placementRequest),
                UUID.randomUUID(),
                betId -> betPlacementService.placeBet(betId, placementRequest),
                this::findBetModel
        );

        BetModel model = result.resource();

        return ResponseEntity
                .created(model.getRequiredLink(IanaLinkRelations.SELF).toUri())
                .header(WebConstants.HEADER_IDEMPOTENCY_REPLAYED, Boolean.toString(result.replayed()))
                .body(model);
    }

    private BetModel findBetModel(UUID id) {
        Bet bet = findBet(id);
        return betModelAssembler.toModel(bet);
    }

    private Bet findBet(UUID id) {
        return betService.findBetById(id);
    }
}
