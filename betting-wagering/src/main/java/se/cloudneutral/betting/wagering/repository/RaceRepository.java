package se.cloudneutral.betting.wagering.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import jakarta.persistence.LockModeType;

import se.cloudneutral.betting.api.model.Outcome;
import se.cloudneutral.betting.wagering.domain.Race;

@Repository
public interface RaceRepository extends JpaRepository<Race, UUID> {
    @Override
    @Query(value = "select r from Race r "
                   + "left join fetch r.bets b "
                   + "where r.id=?1")
    Optional<Race> findById(UUID id);

    /**
     * The race alone, without its bets, locked FOR SHARE: a placement's race check. Placements on a
     * race don't wait for each other; a settlement waits for them. Shared locks are only taken under
     * SERIALIZABLE with enable_shared_locking_for_serializable on (connection-init-sql).
     */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query(value = "select r from Race r where r.id = ?1")
    Optional<Race> findRaceForShare(UUID id);

    /**
     * The race alone, without its bets, locked FOR UPDATE: settlement. Waits for placements in
     * progress on the race, and they wait for it.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(value = "select r from Race r where r.id = ?1")
    Optional<Race> findRaceForUpdate(UUID id);

    @Query(value = "select r.id from Race r "
                   + "left join r.bets b "
                   + "order by b.stake.amount desc, b.payout.amount desc")
    Page<UUID> findRaceIds(Pageable pageable);

    @Query(value = "select r from Race r "
                   + "left join fetch r.bets b "
                   + "where r.id in (?1) order by b.stake.amount desc, b.payout.amount desc")
    List<Race> findRaces(List<UUID> ids);

    @Query(value = "select r from Race r "
                   + "join fetch r.bets b "
                   + "where r.id in (?1)")
    List<Race> findRacesWithBets(List<UUID> ids);

    @Query(value = "select r from Race r "
                   + "order by random() "
                   + "limit 1")
    Optional<Race> getRandomRace();

    @Query(value = "update Race r set r.outcome=:outcome where r.id=:id")
    @Modifying
    int updateRaceOutcome(@Param("id") UUID id, @Param("outcome") Outcome outcome);

    @Query(value = "select r.id from Race r "
                   + "join r.bets b "
                   + "where b.settled = true and b.placementStatus = 'APPROVED'")
    Page<UUID> findRaceIdsWithSettledBets(Pageable pageable);

    @Query(value = "select r.id from Race r "
                   + "join r.bets b "
                   + "where b.settled = false and b.placementStatus = 'APPROVED'")
    Page<UUID> findRaceIdsWithUnsettledBets(Pageable pageable);
}

