package se.cloudneutral.betting.wagering.web;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedResourcesAssembler;
import org.springframework.hateoas.CollectionModel;
import org.springframework.hateoas.PagedModel;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import se.cloudneutral.betting.wagering.domain.Bet;
import se.cloudneutral.betting.wagering.service.BetService;
import se.cloudneutral.betting.wagering.web.assembler.BetModelAssembler;
import se.cloudneutral.betting.wagering.web.model.BetModel;

@RestController
@RequestMapping(path = "/api/bet")
public class BetController {
    @Autowired
    private BetService betService;

    @Autowired
    private BetModelAssembler betModelAssembler;

    @Autowired
    private PagedResourcesAssembler<Bet> betPagedResourcesAssembler;

    @GetMapping
    public PagedModel<BetModel> listBets(@PageableDefault(size = 15) Pageable page) {
        return betPagedResourcesAssembler
                .toModel(betService.findAll(page), betModelAssembler);
    }

    @GetMapping(value = "/unsettled")
    public CollectionModel<BetModel> findAllUnSettled(@PageableDefault(size = 15) Pageable page) {
        return betPagedResourcesAssembler
                .toModel(betService.findUnsettledBets(page), betModelAssembler);
    }

    @GetMapping(value = "/settled")
    public PagedModel<BetModel> findAllSettled(@PageableDefault(size = 30) Pageable page) {
        Page<Bet> bets = betService.findSettledBets(page);
        return betPagedResourcesAssembler
                .toModel(bets, betModelAssembler);
    }

    @GetMapping(value = "/{id}")
    public BetModel getBet(@PathVariable("id") UUID id) {
        return betModelAssembler
                .toModel(betService.findById(id));
    }
}
