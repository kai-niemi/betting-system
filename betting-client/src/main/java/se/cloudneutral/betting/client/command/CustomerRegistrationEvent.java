package se.cloudneutral.betting.client.command;

import se.cloudneutral.betting.client.hypermedia.Representation;

public record CustomerRegistrationEvent(Representation registration) {
}
