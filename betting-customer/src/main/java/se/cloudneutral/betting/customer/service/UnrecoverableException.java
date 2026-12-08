package se.cloudneutral.betting.customer.service;

/**
 * Base type for unrecoverable business exceptions.
 */
public abstract class UnrecoverableException extends RuntimeException {
    protected UnrecoverableException(String message) {
        super(message);
    }
}
