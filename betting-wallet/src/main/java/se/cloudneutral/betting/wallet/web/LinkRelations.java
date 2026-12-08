package se.cloudneutral.betting.wallet.web;

public abstract class LinkRelations {
    public static final String CUSTOMER_REL = "customer-account";

    public static final String CUSTOMERS_REL = "customer-accounts";

    public static final String OPERATOR_REL = "operator-account";

    public static final String OPERATORS_REL = "operator-accounts";

    public static final String ACTUATORS = "actuators";

    private LinkRelations() {
    }

    public static final String CURIE_NAMESPACE = "wallet";

    // Identity of the extension relations, independent of where the server is deployed.
    // Clients match against the expanded URI, so this must never change. Docs are served at /rels/{rel}.
    public static final String REL_URI_TEMPLATE = "https://betting-system.cloudneutral.se/rels/{rel}";
}
