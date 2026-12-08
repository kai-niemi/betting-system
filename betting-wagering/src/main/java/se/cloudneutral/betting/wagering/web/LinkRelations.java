package se.cloudneutral.betting.wagering.web;

import org.springframework.hateoas.LinkRelation;

public abstract class LinkRelations {
    public static final String BETS = "bets";

    public static final String BETS_SETTLED = "bets-settled";

    public static final String BETS_UNSETTLED = "bets-unsettled";

    public static final String RACES = "races";

    public static final String RACES_SETTLED = "races-settled";

    public static final String BET_PLACEMENT = "bet-placement";

    public static final String BET_SETTLEMENT = "bet-settlement";

    public static final LinkRelation RACE = LinkRelation.of("race");

    private LinkRelations() {
    }

    public static final String ACTUATORS_REL = "actuators";

    public static final String CURIE_NAMESPACE = "wagering";

    // Identity of the extension relations, independent of where the server is deployed.
    // Clients match against the expanded URI, so this must never change. Docs are served at /rels/{rel}.
    public static final String REL_URI_TEMPLATE = "https://betting-system.cloudneutral.se/rels/{rel}";
}
