package se.cloudneutral.betting.wagering.service;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import se.cloudneutral.betting.wagering.domain.Bet;
import se.cloudneutral.betting.wagering.repository.BetRepository;

@Service
public class BetService {
    @Autowired
    private BetRepository betRepository;

    public Page<Bet> findPlacedBets(Pageable page, UUID customerId) {
        if (customerId == null) {
            return betRepository.findAllBets(page);
        }
        return betRepository.findPlacedBets(page, customerId);
    }

    public Bet findBetById(UUID id) {
        return betRepository.findById(id)
                .orElseThrow(() -> new NoSuchBetException(id.toString()));
    }
}
