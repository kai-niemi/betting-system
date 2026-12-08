package se.cloudneutral.betting.client.hypermedia;

import java.util.Map;

import tools.jackson.databind.JsonNode;

public record Submission(Template template, Map<String, String> headers, JsonNode body) {
    public static Submission of(Template template, Map<String, String> headers, JsonNode body) {
        return new Submission(template, headers, body);
    }

    public static Submission of(Template template, Map<String, String> headers) {
        return new Submission(template, headers, null);
    }

    public static Submission of(Template template) {
        return new Submission(template, Map.of(), null);
    }

    public static Submission of(Template template, JsonNode body) {
        return new Submission(template, Map.of(), body);
    }
}