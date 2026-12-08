package se.cloudneutral.betting.wagering.service;

public class NoSuchRaceException extends RuntimeException {
    public NoSuchRaceException(String message) {
        super(message);
    }
}
