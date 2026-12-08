package se.cloudneutral.betting.wagering.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * The race can't be settled yet: a bet on it still has a placement waiting for its replies. Settling
 * now would leave that bet unsettled if it were approved afterwards.
 */
@ResponseStatus(HttpStatus.CONFLICT)
public class PlacementsInFlightException extends RuntimeException {
    public PlacementsInFlightException(String message) {
        super(message);
    }
}
