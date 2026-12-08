package se.cloudneutral.betting.client.command;

import org.springframework.hateoas.IanaLinkRelations;

/**
 * The link relations this client understands. Extension relations are identified by their full
 * URI, which is part of the API contract and must match the server's curie template.
 */
public abstract class WalletLinkRelations {
    private WalletLinkRelations() {
    }

    public static final String CUSTOMER_COLL_REL = of("customer-accounts");

    public static final String CUSTOMER_ACCOUNT_REL = of("customer-account");

    public static final String OPERATOR_COLL_REL = of("operator-accounts");

    public static final String OPERATOR_ACCOUNT_REL = of("operator-account");

    // Identity of the extension relations, independent of where the server is deployed.
    // Clients match against the expanded URI, so this must never change. Docs are served at /rels/{rel}.
    public static final String REL_URI_TEMPLATE = "https://betting-system.cloudneutral.se/rels/{rel}";

    // IANA registered relations, used without a prefix

    public static final String SELF = IanaLinkRelations.SELF_VALUE;

    public static final String NEXT = IanaLinkRelations.NEXT_VALUE;

    private static String of(String name) {
        return REL_URI_TEMPLATE.replace("{rel}", name);
    }

}
