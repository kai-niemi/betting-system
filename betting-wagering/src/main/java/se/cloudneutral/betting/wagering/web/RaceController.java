package se.cloudneutral.betting.wagering.web;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedResourcesAssembler;
import org.springframework.hateoas.PagedModel;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import se.cloudneutral.betting.wagering.domain.Race;
import se.cloudneutral.betting.wagering.service.RaceService;
import se.cloudneutral.betting.wagering.web.assembler.RaceModelAssembler;
import se.cloudneutral.betting.wagering.web.model.RaceModel;

@RestController
@RequestMapping(path = "/api/race")
public class RaceController {
    @Autowired
    private RaceService raceService;

    @Autowired
    private RaceModelAssembler raceResourceAssembler;

    @Autowired
    private PagedResourcesAssembler<Race> racePagedResourcesAssembler;

    /**
     * Invoked by web ui to present list of recent bets.
     */
    @GetMapping
    public PagedModel<RaceModel> findAllRaces(
            @PageableDefault(size = 30) Pageable page) {
        return racePagedResourcesAssembler
                .toModel(raceService.findRaces(page), raceResourceAssembler);
    }

    @GetMapping(value = "/settled")
    public PagedModel<RaceModel> findRacesWithSettledBets(
            @PageableDefault(size = 15) Pageable page) {
        return racePagedResourcesAssembler
                .toModel(raceService.findRacesWithSettledBets(page), raceResourceAssembler);
    }

    @GetMapping(value = "/{id}")
    public RaceModel getRaceById(@PathVariable("id") UUID id) {
        return raceResourceAssembler
                .toModel(raceService.getRaceById(id));
    }

}

