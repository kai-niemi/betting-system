package se.cloudneutral.betting.wagering.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * The race no longer accepts bets (README: bet wagering is only allowed on unsettled races).
 */
@ResponseStatus(HttpStatus.CONFLICT)
public class RaceClosedException extends RuntimeException {
    public RaceClosedException(String message) {
        super(message);
    }
}
