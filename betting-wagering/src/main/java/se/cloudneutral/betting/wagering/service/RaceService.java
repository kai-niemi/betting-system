package se.cloudneutral.betting.wagering.service;

import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import se.cloudneutral.betting.core.annotation.TransactionBoundary;
import se.cloudneutral.betting.wagering.domain.Race;
import se.cloudneutral.betting.wagering.repository.RaceRepository;

@Service
public class RaceService {
    @Autowired
    private RaceRepository raceRepository;

    @TransactionBoundary(readOnly = true)
    public Race getRandomRace() {
        return raceRepository.getRandomRace().orElseThrow(() -> new IllegalStateException("No races found"));
    }

    @TransactionBoundary(readOnly = true)
    public Race getRaceById(UUID id) {
        return raceRepository.findById(id).orElseThrow(() -> new NoSuchRaceException(id.toString()));
    }

    @TransactionBoundary(readOnly = true)
    public Page<Race> findRaces(Pageable page) {
        Page<UUID> raceIds = raceRepository.findRaceIds(page);
        List<Race> races = raceRepository.findRaces(raceIds.getContent());
        return new PageImpl<>(races, page, raceIds.getTotalElements());
    }

    @TransactionBoundary(readOnly = true)
    public Page<Race> findRacesWithSettledBets(Pageable page) {
        Page<UUID> raceIds = raceRepository.findRaceIdsWithSettledBets(page);
        List<Race> races = raceRepository.findRacesWithBets(raceIds.getContent());
        return new PageImpl<>(races, page, raceIds.getTotalElements());
    }

    /**
     * Drives the settlement of all races (SettlementController).
     */
    @TransactionBoundary(readOnly = true)
    public Page<Race> findRacesWithUnsettledBets(Pageable page) {
        Page<UUID> raceIds = raceRepository.findRaceIdsWithUnsettledBets(page);
        List<Race> races = raceRepository.findRacesWithBets(raceIds.getContent());
        return new PageImpl<>(races, page, raceIds.getTotalElements());
    }
}
