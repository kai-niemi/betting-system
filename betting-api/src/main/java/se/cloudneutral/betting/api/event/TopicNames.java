package se.cloudneutral.betting.api.event;

public abstract class TopicNames {
    /**
     * Topic name for customer registration events
     */
    public static final String REGISTRATION = "registration";

    /**
     * Topic name for customer bet placement events
     */
    public static final String PLACEMENT = "placement";

    /**
     * Topic name for customer bet settlement events
     */
    public static final String SETTLEMENT = "settlement";


    public static final String WALLET_REGISTRATION = "wallet-" + REGISTRATION;

    public static final String WALLET_PLACEMENT = "wallet-" + PLACEMENT;

    public static final String WALLET_SETTLEMENT = "wallet-" + SETTLEMENT;


    public static final String CUSTOMER_PLACEMENT = "customer-" + PLACEMENT;


    public static final String WAGERING_REGISTRATION = "wagering-" + REGISTRATION;


    /**
     * Pairs of participant replies, joined by the coordinator's stream topology and consumed by its
     * decision listener. Internal to the coordinator.
     */
    public static final String PLACEMENT_REPLIES = PLACEMENT + "-replies";

    public static final String REGISTRATION_REPLIES = REGISTRATION + "-replies";

    private TopicNames() {
    }
}
