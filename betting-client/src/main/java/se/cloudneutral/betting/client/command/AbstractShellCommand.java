package se.cloudneutral.betting.client.command;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;

import se.cloudneutral.betting.client.support.GenericEvent;

public abstract class AbstractShellCommand {
    @Autowired
    private ApplicationEventPublisher applicationEventPublisher;

    protected <T> void publishEvent(T event) {
        applicationEventPublisher.publishEvent(GenericEvent.of(this, event));
    }
}
