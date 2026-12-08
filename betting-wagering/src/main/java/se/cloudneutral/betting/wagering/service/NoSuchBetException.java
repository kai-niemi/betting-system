package se.cloudneutral.betting.wagering.service;

public class NoSuchBetException extends RuntimeException {
    public NoSuchBetException(String message) {
        super(message);
    }
}
