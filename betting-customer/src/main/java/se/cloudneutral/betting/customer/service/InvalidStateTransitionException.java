package se.cloudneutral.betting.customer.service;

public class InvalidStateTransitionException extends UnrecoverableException {
    public InvalidStateTransitionException(String message) {
        super(message);
    }
}
