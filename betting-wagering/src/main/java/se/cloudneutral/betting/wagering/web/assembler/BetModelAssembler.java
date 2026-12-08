package se.cloudneutral.betting.wagering.web.assembler;

import org.springframework.hateoas.server.mvc.RepresentationModelAssemblerSupport;
import org.springframework.stereotype.Component;

import se.cloudneutral.betting.wagering.domain.Bet;
import se.cloudneutral.betting.wagering.web.BetController;
import se.cloudneutral.betting.wagering.web.LinkRelations;
import se.cloudneutral.betting.wagering.web.RaceController;
import se.cloudneutral.betting.wagering.web.model.BetModel;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@Component
public class BetModelAssembler extends RepresentationModelAssemblerSupport<Bet, BetModel> {
    public BetModelAssembler() {
        super(BetController.class, BetModel.class);
    }

    @Override
    public BetModel toModel(Bet entity) {
        BetModel model = new BetModel();
        model.setBetType(entity.getBetType());
        model.setCustomerId(entity.getCustomerId());
        model.setCustomerName(entity.getCustomerName());
        model.setJurisdiction(entity.getJurisdiction());
        model.setPayout(entity.getPayout());
        model.setPlacementStatus(entity.getPlacementStatus());
        model.setPlacementStatusDetail(entity.getPlacementStatusDetail());
        model.setSettled(entity.isSettled());
        model.setSettlementStatus(entity.getSettlementStatus());
        model.setSettlementStatusDetail(entity.getSettlementStatusDetail());
        model.setStake(entity.getStake());

        model.add(linkTo(methodOn(BetController.class)
                        .getBet(entity.getId()))
                        .withSelfRel())
                .add(linkTo(methodOn(RaceController.class)
                        .getRaceById(entity.getRace().getId()))
                        .withRel(LinkRelations.RACE)
                );
        return model;
    }
}
