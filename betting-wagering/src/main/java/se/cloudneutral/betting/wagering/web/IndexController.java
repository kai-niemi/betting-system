package se.cloudneutral.betting.wagering.web;

import org.springframework.hateoas.Link;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import se.cloudneutral.betting.wagering.web.model.EmptyModel;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.linkTo;
import static org.springframework.hateoas.server.mvc.WebMvcLinkBuilder.methodOn;

@RestController
@RequestMapping(path = "/")
public class IndexController {
    @GetMapping
    public EmptyModel index() {
        return new EmptyModel()
                .add(linkTo(methodOn(getClass())
                        .index())
                        .withSelfRel())
                .add(Link.of(ServletUriComponentsBuilder.fromCurrentContextPath()
                                .pathSegment("actuator")
                                .buildAndExpand()
                                .toUriString())
                        .withRel(LinkRelations.ACTUATORS_REL)
                        .withTitle("Spring boot actuators"))
                .add(linkTo(methodOn(BetController.class)
                        .listPlacedBets(null, null))
                        .withRel(LinkRelations.BETS)
                        .withTitle("Collection of placed bets, optionally for one customer"))
                .add(linkTo(methodOn(RaceController.class)
                        .findAllRaces(null))
                        .withRel(LinkRelations.RACES)
                        .withTitle("Collection of races"))
                .add(linkTo(methodOn(RaceController.class)
                        .getRaceById(null))
                        .withRel(LinkRelations.RACE)
                        .withTitle("A race by id"))
                .add(linkTo(methodOn(RaceController.class)
                        .findRacesWithSettledBets(null))
                        .withRel(LinkRelations.RACES_SETTLED)
                        .withTitle("Collection of races with settled bets"))
                .add(linkTo(methodOn(PlacementController.class)
                        .getPlacementForm())
                        .withRel(LinkRelations.BET_PLACEMENT)
                        .withTitle("Form template for placing a bet"))
                .add(linkTo(methodOn(SettlementController.class)
                        .settleBets(null))
                        .withRel(LinkRelations.BET_SETTLEMENT)
                        .withTitle("Settle bets for specified race or all"));
    }

}
