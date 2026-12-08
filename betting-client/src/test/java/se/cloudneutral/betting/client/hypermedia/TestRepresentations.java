package se.cloudneutral.betting.client.hypermedia;

import java.io.IOException;
import java.io.InputStream;

import tools.jackson.databind.json.JsonMapper;

/**
 * Builds representations from JSON for tests outside this package (the constructor is package private).
 */
public final class TestRepresentations {
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private TestRepresentations() {
    }

    public static Representation of(String json) {
        return new Representation(MAPPER.readTree(json));
    }

    /**
     * @param name a recorded response in src/test/resources/hal
     */
    public static Representation fixture(String name) {
        try (InputStream in = TestRepresentations.class.getResourceAsStream("/hal/" + name)) {
            return new Representation(MAPPER.readTree(in));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
