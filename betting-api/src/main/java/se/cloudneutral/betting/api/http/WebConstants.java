package se.cloudneutral.betting.api.http;

public abstract class WebConstants {
    public static final String HEADER_IDEMPOTENCY_KEY = "Idempotency-Key";

    public static final String HEADER_IDEMPOTENCY_REPLAYED = "Idempotency-Replayed";

    /**
     * Idempotency scope used when the request carries no authenticated principal.
     */
    public static final String ANONYMOUS_SCOPE = "anonymous";

    /**
     * The only detail a 5xx ProblemDetail carries. Exception messages can contain SQL, constraint
     * names and personal data; the full error goes to the server log.
     */
    public static final String SERVER_ERROR_DETAIL = "An unexpected error occurred. The details are in the server log.";

    private WebConstants() {
    }
}
