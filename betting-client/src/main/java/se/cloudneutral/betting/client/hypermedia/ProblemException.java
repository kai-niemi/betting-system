package se.cloudneutral.betting.client.hypermedia;

import java.net.URI;

import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;

import tools.jackson.databind.JsonNode;

/**
 * An error response; the message carries the RFC 9457 problem title and detail returned by the server.
 */
public class ProblemException extends RuntimeException {
    static ProblemException of(HttpMethod method, URI uri, HttpStatusCode status, JsonNode problem) {
        String title = problem.path("title").asString(status.toString());
        String detail = problem.path("detail").asString("");
        return new ProblemException("%s %s: %d %s %s".formatted(method, uri, status.value(), title, detail).strip(),
                status);
    }

    private final HttpStatusCode status;

    public ProblemException(String message, HttpStatusCode status) {
        super(message);
        this.status = status;
    }

    public HttpStatusCode getStatus() {
        return status;
    }
}
