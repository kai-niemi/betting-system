package se.cloudneutral.betting.customer.web;

/**
 * The link relations this client understands. Extension relations are identified by their full
 * URI, which is part of the API contract and must match the server's curie template.
 */
public abstract class LinkRelations {
    private LinkRelations() {
    }

    public static final String ACTUATORS_REL = "actuators";

    public static final String CUSTOMER_REL = "customer";

    public static final String CUSTOMER_COLL_REL = "customers";

    public static final String REGISTRATION_REL = "registration";

    public static final String CURIE_NAMESPACE = "customer";

    // Identity of the extension relations, independent of where the server is deployed.
    // Clients match against the expanded URI, so this must never change. Docs are served at /rels/{rel}.
    public static final String REL_URI_TEMPLATE = "https://betting-system.cloudneutral.se/rels/{rel}";

    // IANA registered relations, used without a prefix

    public static final String SELF = "self";

    public static final String NEXT = "next";

    private static String of(String name) {
        return REL_URI_TEMPLATE.replace("{rel}", name);
    }
}
