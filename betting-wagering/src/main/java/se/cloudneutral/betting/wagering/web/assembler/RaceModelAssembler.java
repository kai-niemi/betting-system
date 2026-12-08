package se.cloudneutral.betting.wagering.web.assembler;

import org.springframework.hateoas.mediatype.Affordances;
import org.springframework.hateoas.server.mvc.RepresentationModelAssemblerSupport;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.api.http.WritablePayloadMetadata;
import se.cloudneutral.betting.api.model.Outcome;
import se.cloudneutral.betting.wagering.domain.Race;
import se.cloudneutral.betting.wagering.web.LinkRelations;
import se.cloudneutral.betting.wagering.web.RaceController;
import se.cloudneutral.betting.wagering.web.SettlementController;
import se.cloudneutral.betting.wagering.web.SettlementRequest;
import se.cloudneutral.betting.wagering.web.model.RaceModel;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@Component
public class RaceModelAssembler
        extends RepresentationModelAssemblerSupport<Race, RaceModel> {
    public RaceModelAssembler() {
        super(RaceController.class, RaceModel.class);
    }

    @Override
    public RaceModel toModel(Race entity) {
        RaceModel model = new RaceModel();
        model.setId(entity.getId());
        model.setTrack(entity.getTrack());
        model.setHorse(entity.getHorse());
        model.setOdds(entity.getOdds());
        model.setTotalPayout(entity.getTotalPayout());
        model.setTotalWager(entity.getTotalWager());
        model.setTotalBets(entity.getTotalBets());
        model.setDate(entity.getDate());
        model.setOutcome(entity.getOutcome() != null ? entity.getOutcome() : Outcome.PENDING);

        model.add(linkTo(methodOn(RaceController.class)
                .getRaceById(entity.getId()))
                .withSelfRel());

        // Only an open race can be settled: settling it settles every approved bet on it. Built
        // rather than derived with afford(..), see SettlementController.getSettlementForm
        if (model.getOutcome() == Outcome.PENDING) {
            model.add(Affordances.of(linkTo(methodOn(SettlementController.class)
                            .settleBets(entity.getId(), null))
                            .withRel(LinkRelations.BET_SETTLEMENT)
                            .withTitle("Settle this race and every approved bet on it"))
                    .afford(HttpMethod.POST)
                    .withName("settleRace")
                    .withInput(WritablePayloadMetadata.of(SettlementRequest.class))
                    .withInputMediaType(MediaType.APPLICATION_JSON)
                    .toLink());
        }

        return model;
    }
}

