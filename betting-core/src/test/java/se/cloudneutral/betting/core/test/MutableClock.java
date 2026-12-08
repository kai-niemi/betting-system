package se.cloudneutral.betting.core.test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A {@link Clock} that tests move explicitly instead of sleeping. Thread-safe, so it can
 * be shared with code under test that reads it from other threads. Clocks derived through
 * {@link #withZone(ZoneId)} share the same instant.
 */
public final class MutableClock extends Clock {
    private final AtomicReference<Instant> instant;

    private final ZoneId zone;

    public MutableClock(Instant start) {
        this(new AtomicReference<>(start), ZoneOffset.UTC);
    }

    public static MutableClock startingAt(Instant start) {
        return new MutableClock(start);
    }

    private MutableClock(AtomicReference<Instant> instant, ZoneId zone) {
        this.instant = instant;
        this.zone = zone;
    }

    public void advance(Duration duration) {
        instant.updateAndGet(current -> current.plus(duration));
    }

    public void set(Instant newInstant) {
        instant.set(newInstant);
    }

    @Override
    public Instant instant() {
        return instant.get();
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId newZone) {
        return new MutableClock(instant, newZone);
    }

    @Override
    public String toString() {
        return "MutableClock[" + instant.get() + "," + zone + "]";
    }
}
