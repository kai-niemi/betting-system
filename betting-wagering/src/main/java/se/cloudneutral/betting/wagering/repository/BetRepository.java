package se.cloudneutral.betting.wagering.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import se.cloudneutral.betting.wagering.domain.Bet;

@Repository
public interface BetRepository extends JpaRepository<Bet, UUID> {
    @Query(value = "select b from Bet b "
                   + "join fetch b.race r "
                   + "order by b.insertedAt desc")
    Page<Bet> findAllBets(Pageable pageable);

    @Query("select b from Bet b "
           + "join fetch b.race r "
           + "where (:customerId is null or b.customerId = :customerId) "
           + "and b.placementStatus = 'APPROVED' "
           + "order by b.insertedAt desc")
    Page<Bet> findPlacedBets(Pageable pageable,
                             @Param("customerId") UUID customerId);

    @Query(value = "select b from Bet b "
                   + "join b.race r "
                   + "where b.settled = false and b.placementStatus = 'APPROVED' "
                   + "and r.id = ?1")
    List<Bet> findUnsettledBetsWithRaceId(UUID raceId);

    /**
     * Whether a bet on the race has a placement saga still waiting for its replies. Read by settlement
     * after it has locked the race, so a placement started concurrently (holding the race FOR SHARE)
     * has committed and is seen; one decided concurrently conflicts under SERIALIZABLE.
     */
    @Query(value = "select exists (select 1 from bet b join saga s on s.id = b.id and s.type = 'placement' "
                   + "where b.race_id = ?1 and s.state = 'AWAITING_REPLIES')", nativeQuery = true)
    boolean existsPlacementInFlight(UUID raceId);

    @Override
    @Query(value = "select b from Bet b "
                   + "join fetch b.race r "
                   + "where b.id=?1")
    Optional<Bet> findById(UUID id);
}
