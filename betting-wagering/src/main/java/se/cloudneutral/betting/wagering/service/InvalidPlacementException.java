package se.cloudneutral.betting.wagering.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * A placement request that can never be valid, such as a stake that isn't positive.
 */
@ResponseStatus(HttpStatus.BAD_REQUEST)
public class InvalidPlacementException extends RuntimeException {
    public InvalidPlacementException(String message) {
        super(message);
    }
}
